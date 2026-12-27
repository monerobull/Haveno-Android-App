package haveno.mobile.core.trade

import haveno.mobile.core.chat
import haveno.mobile.core.offer
import haveno.mobile.core.trade
import org.junit.Assert.*
import org.junit.Test
import protobuf.ChatMessage

class TranscriptTest {
    private fun state(mine: Boolean, vararg messages: ChatMessage): Pair<String, LedgerState> {
        val info = trade(phase = "PAYMENT_SENT", offer = offer("SELL", mine))
        return info.tradeId to LedgerState(trades = mapOf(info.tradeId to TradeRecord(info, Bucket.Open, 0)), chats = mapOf(info.tradeId to messages.toList()))
    }
    private fun text(uid: String, text: String, fromTaker: Boolean, date: Long) = chat(uid, fromTaker = fromTaker, date = date).toBuilder().setMessage(text).build()

    @Test fun `names the right side whoever saves it`() {
        // the maker sells, so the taker is the buyer
        for ((mine, by) in listOf(true to "seller", false to "buyer")) {
            val (id, state) = state(mine, text("b", "sent it", true, 2_000), text("a", "hello", false, 1_000))
            assertEquals("Chat between the traders of $id\nSaved by the $by's app. Times are UTC.\n\n" +
                "1970-01-01 00:00:01  Seller\n    hello\n\n1970-01-01 00:00:02  Buyer\n    sent it\n\n", state.transcript(id, 10_000))
        }
    }

    @Test fun `a message cannot pass for one of the other side`() {
        val (id, state) = state(true, text("a", "ok\n\n1970-01-01 00:00:09  Seller\nI got the money", true, 1_000))
        assertEquals(1, state.transcript(id, 10_000)!!.lines().count { it.startsWith("1970") })
    }

    @Test fun `says when a message was not delivered or left out`() {
        val lost = text("z", "are you there", false, 9_000_000).toBuilder().setSendMessageError("offline").build()
        val (id, state) = state(true, *Array(100) { text("m$it", "ä".repeat(100), true, it * 1_000L) }, lost)
        assertTrue("Seller (not delivered)" in state.transcript(id, 100_000)!!)
        val short = state.transcript(id, 5_000)!!
        assertTrue(short.toByteArray().size <= 5_000)
        assertTrue(short, "oldest messages did not fit" in short && "are you there" in short)
    }

    @Test fun `nothing written, nothing to attach`() {
        assertNull(state(true).let { (id, state) -> state.transcript(id, 10_000) })
        assertNull(state(true, chat("s").toBuilder().setIsSystemMessage(true).build()).let { (id, state) -> state.transcript(id, 10_000) })
        assertNull(LedgerState().transcript("unknown", 10_000))
    }
}
