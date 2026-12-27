package haveno.mobile.core.trade

import haveno.mobile.core.*
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.DaemonError.Kind
import haveno.proto.grpc.NotificationMessage
import haveno.proto.grpc.NotificationMessage.NotificationType
import haveno.proto.grpc.TradeInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import protobuf.PaymentAccountPayload
import protobuf.SupportType

class TradeLedgerTest {
    private val daemon = FakeDaemon()
    private val store = MemoryStore()
    private val events = mutableListOf<TradeEvent>()
    private var now = 1000L
    private fun ledger(endpoint: String = "local") = TradeLedger(endpoint, daemon, store, { events += it }, { now++ })
    private fun push(trade: TradeInfo) = NotificationMessage.newBuilder().setType(NotificationType.TRADE_UPDATE).setTrade(trade).build()

    @Test fun `failed trades are listed like any other`() = runTest {
        daemon.set(Bucket.Failed, trade("f-1"))
        val ledger = ledger().apply { refresh() }
        assertEquals(Bucket.Failed, ledger.state.value.trades["f-1"]!!.bucket)
    }

    @Test fun `one broken list hides nothing and is reported`() = runTest {
        daemon.set(Bucket.Open, trade("a-1"))
        daemon.set(Bucket.Closed, trade("c-1"))
        val ledger = ledger().apply { refresh() }
        daemon.failing["disputes"] = DaemonError(Kind.Rejected, "boom")
        daemon.failing["CLOSED"] = DaemonError(Kind.Unreachable, "gone")
        ledger.refresh()
        val state = ledger.state.value
        assertEquals(setOf("a-1", "c-1"), state.trades.keys)
        assertEquals("gone", state.sources[Source.Closed]!!.error!!.message)
        assertNotNull(state.sources[Source.Closed]!!.updatedAt)
        assertNull(state.trades["c-1"]!!.missingSince)
    }

    @Test fun `nothing is known until every list was read`() = runTest {
        daemon.failing["OPEN"] = DaemonError(Kind.NotReady, "wallet is not yet available")
        val ledger = ledger().apply { refresh() }
        assertFalse(ledger.state.value.complete)
        daemon.failing.clear()
        ledger.refresh(full = false) // still reads everything because it has never seen it
        assertTrue(ledger.state.value.complete)
    }

    @Test fun `saved trades are there before the daemon answers`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "PAYMENT_SENT"))
        ledger().refresh()
        val restarted = ledger().apply { load() }
        assertEquals(Step.Verifying, restarted.state.value.trades["a-1"]!!.view.step)
        assertFalse(restarted.state.value.complete)
    }

    @Test fun `saved trades of another daemon are not shown`() = runTest {
        daemon.set(Bucket.Open, trade("a-1"))
        ledger().refresh()
        assertTrue(ledger("remote-x").apply { load() }.state.value.trades.isEmpty())
    }

    @Test fun `a light refresh follows a trade that moved to history`() = runTest {
        daemon.set(Bucket.Open, trade("a-1"))
        val ledger = ledger().apply { refresh() }
        daemon.set(Bucket.Open)
        daemon.set(Bucket.Closed, trade("a-1", "PAYMENT_RECEIVED"))
        ledger.refresh(full = false)
        assertEquals(Bucket.Closed, ledger.state.value.trades["a-1"]!!.bucket)
    }

    @Test fun `a trade the daemon forgot is kept, flagged and reported once`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "DEPOSITS_UNLOCKED"))
        val ledger = ledger().apply { refresh() }
        daemon.set(Bucket.Open)
        ledger.refresh(); ledger.refresh()
        val record = ledger.state.value.trades["a-1"]!!
        assertNotNull(record.missingSince)
        assertFalse(record.neverStarted)
        assertEquals(1, events.count { it is TradeEvent.Vanished })
        assertNotNull(ledger().apply { load() }.state.value.trades["a-1"]!!.missingSince)
    }

    @Test fun `an empty answer from a daemon that is still starting proves nothing`() = runTest {
        daemon.set(Bucket.Open, trade("a-1"))
        val ledger = ledger().apply { refresh() }
        daemon.set(Bucket.Open); daemon.started = false
        ledger.refresh()
        assertNull(ledger.state.value.trades["a-1"]!!.missingSince)
        daemon.started = true
        ledger.refresh()
        assertNotNull(ledger.state.value.trades["a-1"]!!.missingSince)
    }

    @Test fun `a trade between two lists is not called missing`() = runTest {
        daemon.set(Bucket.Closed, trade("a-1"))
        val ledger = ledger().apply { refresh() }
        // reopened after the open list was read, so neither list has it in this round
        daemon.beforeReply = { if (it == "CLOSED") { daemon.set(Bucket.Closed); daemon.set(Bucket.Open, trade("a-1")) } }
        ledger.refresh()
        assertNull(ledger.state.value.trades["a-1"]!!.missingSince)
        daemon.beforeReply = {}
        ledger.refresh()
        assertEquals(Bucket.Open, ledger.state.value.trades["a-1"]!!.bucket)
    }

    @Test fun `a vanished trade that never took a deposit is harmless`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "INIT"))
        val ledger = ledger().apply { refresh() }
        daemon.set(Bucket.Open)
        ledger.refresh()
        assertTrue(ledger.state.value.trades["a-1"]!!.neverStarted)
        assertTrue(events.none { it is TradeEvent.Vanished })
    }

    @Test fun `dismissing hides a missing trade until the daemon lists it again`() = runTest {
        daemon.set(Bucket.Open, trade("a-1"))
        val ledger = ledger().apply { refresh() }
        ledger.dismissMissing("a-1")
        assertTrue("a-1" in ledger.state.value.trades) // not missing, so not dismissable
        daemon.set(Bucket.Open)
        ledger.refresh()
        ledger.dismissMissing("a-1")
        assertFalse("a-1" in ledger.state.value.trades)
        daemon.set(Bucket.Failed, trade("a-1"))
        ledger.refresh()
        assertTrue("a-1" in ledger.state.value.trades)
    }

    @Test fun `a change that happened while the app was dead is still reported`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "DEPOSITS_PUBLISHED"))
        ledger().refresh()
        assertTrue(events.isEmpty())
        daemon.set(Bucket.Open, trade("a-1", "DEPOSITS_UNLOCKED"))
        ledger().apply { load(); refresh() }
        assertEquals(Need.SendPayment, (events.single() as TradeEvent.Progress).view.need)
        events.clear()
        ledger().apply { load(); refresh() }
        assertTrue("told twice: $events", events.isEmpty())
    }

    @Test fun `first contact with an account is quiet`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "DEPOSITS_UNLOCKED"))
        daemon.set(Bucket.Closed, trade("c-1", "PAYMENT_RECEIVED"))
        daemon.disputes += dispute("c-1", chat("old", "c-1", fromTaker = false, type = SupportType.ARBITRATION))
        val ledger = ledger().apply { refresh() }
        assertTrue(events.isEmpty())
        assertEquals(0, ledger.state.value.unread("c-1"))
    }

    @Test fun `my offer being taken is an event`() = runTest {
        val ledger = ledger().apply { refresh() }
        daemon.set(Bucket.Open, trade("a-1", offer = offer("SELL", mine = true)))
        ledger.refresh()
        assertEquals(listOf(TradeEvent.OfferTaken("a-1")), events)
    }

    @Test fun `an update for one trade never touches another`() = runTest {
        daemon.set(Bucket.Open, trade("a-1"), trade("b-1"))
        val ledger = ledger().apply { refresh() }
        ledger.apply(push(trade("b-1", "DEPOSITS_UNLOCKED")))
        assertEquals(Step.Opening, ledger.state.value.trades["a-1"]!!.view.step)
        assertEquals(Step.Payment, ledger.state.value.trades["b-1"]!!.view.step)
    }

    @Test fun `a push during a slow read is not overwritten by the older read`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "DEPOSITS_PUBLISHED"))
        val ledger = ledger().apply { refresh() }
        daemon.beforeReply = { if (it == "disputes") ledger.apply(push(trade("a-1", "DEPOSITS_UNLOCKED"))) }
        ledger.refresh()
        assertEquals(Step.Payment, ledger.state.value.trades["a-1"]!!.view.step)
        assertEquals(1, events.size)
    }

    @Test fun `chat messages go to their own trade once`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "DEPOSITS_UNLOCKED"), trade("b-1", "DEPOSITS_UNLOCKED"))
        val ledger = ledger().apply { refresh() }
        val message = chat("m1", "b-1")
        repeat(2) { ledger.apply(NotificationMessage.newBuilder().setType(NotificationType.CHAT_MESSAGE).setChatMessage(message).build()) }
        daemon.chats["b-1"] = listOf(message)
        ledger.refresh()
        val state = ledger.state.value
        assertEquals(0, state.unread("a-1"))
        assertEquals(1, state.unread("b-1"))
        assertEquals(1, events.count { it is TradeEvent.Message })
        ledger.markRead("b-1", ChatKind.Trader)
        assertEquals(0, ledger.state.value.unread("b-1"))
    }

    @Test fun `my own messages are recognised in both roles`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "DEPOSITS_UNLOCKED"), trade("b-1", "DEPOSITS_UNLOCKED", offer = offer(mine = true)))
        daemon.chats["a-1"] = listOf(chat("t", "a-1", fromTaker = true), chat("m", "a-1", fromTaker = false))
        daemon.chats["b-1"] = listOf(chat("t2", "b-1", fromTaker = true))
        val state = ledger().apply { refresh() }.state.value
        assertEquals(listOf(true, false), state.chats["a-1"]!!.map { state.isMine(it, "a-1", ChatKind.Trader) })
        assertFalse(state.isMine(state.chats["b-1"]!!.single(), "b-1", ChatKind.Trader))
    }

    @Test fun `chat history survives the trade closing`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "PAYMENT_SENT"))
        daemon.chats["a-1"] = listOf(chat("m1"))
        val ledger = ledger().apply { refresh() }
        daemon.set(Bucket.Open); daemon.chats.clear()
        daemon.set(Bucket.Closed, trade("a-1", "PAYMENT_RECEIVED"))
        ledger.refresh()
        assertEquals(1, ledger.state.value.chats["a-1"]!!.size)
    }

    @Test fun `a dispute without its trade is still visible`() = runTest {
        daemon.disputes += dispute("x-1")
        val ledger = ledger().apply { refresh() }
        assertEquals("x-1", ledger.state.value.orphanDisputes.single().tradeId)
        daemon.disputes.clear()
        ledger.refresh()
        assertEquals(1, ledger.state.value.disputes.size)
    }

    @Test fun `bank details are not written to storage`() = runTest {
        daemon.set(Bucket.Open, trade("a-1") {
            contractAsJson = "DE89SECRET"
            contractBuilder.makerPaymentAccountPayload = PaymentAccountPayload.newBuilder().setId("DE89SECRET").build()
        })
        val ledger = ledger().apply { refresh() }
        assertFalse(store.saved!!.toByteString().toStringUtf8().contains("DE89SECRET"))
        assertTrue(ledger.state.value.trades["a-1"]!!.info.contractAsJson.isNotEmpty())
    }

    private fun mine(id: String) = offer(mine = true).toBuilder().setId(id).setChallenge("secret words").build()
    private val lost get() = events.filterIsInstance<TradeEvent.OfferLost>().map { it.tradeId }

    @Test fun `an offer the daemon took down is reported once, also after a restart`() = runTest {
        ledger().apply { refresh(); sawOffers(listOf(mine("o-1"), mine("o-2"))) }
        val ledger = ledger().apply { load(); sawOffers(listOf(mine("o-2"))) }
        assertEquals("the trade it became may not have been read yet", emptyList<String>(), lost)
        ledger.refresh()
        ledger.sawOffers(listOf(mine("o-2")))
        ledger.sawOffers(listOf(mine("o-2")))
        assertEquals(listOf("o-1"), lost)
        assertEquals(setOf("o-1"), ledger().apply { load() }.state.value.lostOffers.keys)
        assertFalse("secret words" in store.saved!!.toByteArray().decodeToString())
        ledger.dismissLostOffers()
        assertTrue(ledger.state.value.lostOffers.isEmpty())
    }

    @Test fun `an offer that was taken or withdrawn is not lost`() = runTest {
        val ledger = ledger().apply { refresh(); sawOffers(listOf(mine("taken-1"), mine("withdrawn-1"))) }
        ledger.withdrawing("withdrawn-1") {}
        ledger.sawOffers(emptyList())
        daemon.set(Bucket.Open, trade("taken-1", "DEPOSITS_PUBLISHED"))
        ledger.refresh()
        repeat(2) { ledger.sawOffers(emptyList()) }
        assertEquals(emptyList<String>(), lost)
    }

    @Test fun `an offer that could not be withdrawn is still watched`() = runTest {
        val ledger = ledger().apply { refresh(); sawOffers(listOf(mine("o-1"))) }
        runCatching { ledger.withdrawing("o-1") { throw DaemonError(Kind.Rejected, "reserved") } }
        ledger.sawOffers(listOf(mine("o-1")))
        ledger.sawOffers(emptyList())
        ledger.refresh()
        ledger.sawOffers(emptyList())
        assertEquals(listOf("o-1"), lost)
    }

    @Test fun `a completed trade is in history at once`() = runTest {
        daemon.set(Bucket.Open, trade("a-1", "PAYMENT_RECEIVED") { isPayoutPublished = true })
        val ledger = ledger().apply { refresh() }
        assertEquals(Need.Close, ledger.state.value.trades["a-1"]!!.view.need)
        ledger.put(trade("a-1", "PAYMENT_RECEIVED") { isPayoutPublished = true; isCompleted = true })
        assertEquals(Need.Nothing, ledger.state.value.trades["a-1"]!!.view.need)
    }
}
