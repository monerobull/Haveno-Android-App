package haveno.mobile.core.trade

import haveno.mobile.core.offer
import haveno.mobile.core.trade
import haveno.proto.grpc.TradeInfo
import org.junit.Assert.*
import org.junit.Test

class TradeViewTest {
    private fun view(info: TradeInfo, bucket: Bucket = Bucket.Open) = TradeView.of(info, bucket)
    private val iAmSeller = offer("SELL", mine = true)

    @Test fun `side follows direction and ownership`() {
        assertEquals(Side.Buyer, TradeView.mySide(trade(offer = offer("SELL", false))))
        assertEquals(Side.Seller, TradeView.mySide(trade(offer = offer("SELL", true))))
        assertEquals(Side.Buyer, TradeView.mySide(trade(offer = offer("BUY", true))))
        assertEquals(Side.Seller, TradeView.mySide(trade(offer = offer("BUY", false))))
    }

    @Test fun `every state the daemon can report has text for both sides`() {
        val phases = protobuf.Trade.Phase.entries.map { it.name }
        val states = protobuf.Trade.State.entries.map { it.name }
        val disputes = protobuf.Trade.DisputeState.entries.map { it.name }
        for (bucket in Bucket.entries) for (o in listOf(offer(), iAmSeller)) for (phase in phases) for (state in states) for (d in disputes) {
            val v = view(trade(phase = phase, state = state, offer = o) { disputeState = d }, bucket)
            assertTrue(v.headline.isNotBlank() && v.explanation.isNotBlank())
        }
    }

    @Test fun `only the buyer is asked to pay and only when it is safe`() {
        assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_CONFIRMED")).need)
        assertEquals(Need.SendPayment, view(trade(phase = "DEPOSITS_UNLOCKED")).need)
        assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_UNLOCKED", offer = iAmSeller)).need)
        assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_UNLOCKED") { hasValidDepositAmounts = false }).need)
        assertEquals(Need.FinishCancel, view(trade(phase = "DEPOSITS_UNLOCKED") { isCancelSigned = true }).need)
        assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_UNLOCKED") { buyerCancelState = "REQUESTED" }).need)
        assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_UNLOCKED") { disputeState = "DISPUTE_OPENED" }).need)
        assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_UNLOCKED"), Bucket.Failed).need)
    }

    @Test fun `only the seller releases and only after the buyer paid`() {
        assertEquals(Need.ConfirmReceipt, view(trade(phase = "PAYMENT_SENT", offer = iAmSeller)).need)
        assertEquals(Need.Nothing, view(trade(phase = "PAYMENT_SENT")).need)
        assertEquals(Need.Nothing, view(trade(phase = "PAYMENT_RECEIVED", offer = iAmSeller)).need)
        assertEquals(Need.Nothing, view(trade(phase = "PAYMENT_SENT", offer = iAmSeller) { disputeState = "DISPUTE_OPENED" }).need)
    }

    @Test fun `payments can be confirmed while a dispute is open`() {
        val open = listOf("DISPUTE_PREPARING", "DISPUTE_REQUESTED", "DISPUTE_OPENED", "ARBITRATOR_SENT_DISPUTE_CLOSED_MSG")
        for (d in open) {
            val pay = view(trade(phase = "DEPOSITS_UNLOCKED") { disputeState = d })
            assertEquals(d, Need.SendPayment, pay.action); assertTrue(pay.explanation, "already sent the payment" in pay.explanation)
            val release = view(trade(phase = "PAYMENT_SENT", offer = iAmSeller) { disputeState = d })
            assertEquals(d, Need.ConfirmReceipt, release.action); assertTrue(release.explanation, "still release" in release.explanation)
            // the arbitrator is at it, so the app does not press for it
            assertEquals(Need.Nothing, pay.need); assertEquals(Need.Nothing, release.need)
            assertEquals(Need.ResendPaymentSent, view(trade(phase = "PAYMENT_SENT", state = "BUYER_SEND_FAILED_PAYMENT_SENT_MSG") { disputeState = d }).action)
            assertEquals(Need.ResendReceipt, view(trade(phase = "PAYMENT_RECEIVED", state = "SELLER_SEND_FAILED_PAYMENT_RECEIVED_MSG", offer = iAmSeller) { disputeState = d }).action)

            // nothing the daemon would refuse
            for (phase in listOf("DEPOSITS_PUBLISHED", "DEPOSITS_CONFIRMED", "PAYMENT_SENT", "PAYMENT_RECEIVED")) assertEquals(phase, Need.Nothing, view(trade(phase = phase) { disputeState = d }).action)
            for (phase in listOf("DEPOSITS_CONFIRMED", "DEPOSITS_UNLOCKED", "PAYMENT_RECEIVED")) assertEquals(phase, Need.Nothing, view(trade(phase = phase, offer = iAmSeller) { disputeState = d }).action)
            assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_UNLOCKED") { disputeState = d; hasValidDepositAmounts = false }).action)
            assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_UNLOCKED") { disputeState = d; isCancelSigned = true }).action)
            assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_UNLOCKED") { disputeState = d }, Bucket.Failed).action)
            assertEquals(Need.Close, view(trade(phase = "PAYMENT_SENT", offer = iAmSeller) { disputeState = d; isPayoutPublished = true }).action)
        }
        assertEquals(Need.Nothing, view(trade(phase = "PAYMENT_SENT", offer = iAmSeller) { disputeState = "DISPUTE_CLOSED" }).action)
        // without a dispute there is only what the trade needs
        assertEquals(Need.Nothing, view(trade(phase = "DEPOSITS_UNLOCKED")).option)
    }

    @Test fun `tells who ended a dispute`() {
        fun headline(phase: String, offer: haveno.proto.grpc.OfferInfo) = view(trade(phase = phase, offer = offer) { disputeState = "DISPUTE_CLOSED"; isPayoutPublished = true }).headline
        assertEquals("Settled by the arbitrator", headline("PAYMENT_SENT", offer())); assertEquals("Settled by the arbitrator", headline("DEPOSITS_UNLOCKED", iAmSeller))
        assertEquals("You received your XMR", headline("PAYMENT_RECEIVED", offer())); assertEquals("Trade completed", headline("PAYMENT_RECEIVED", iAmSeller))
    }

    @Test fun `undelivered confirmations can be repeated`() {
        // the daemon reports is_payment_sent=false here although the buyer has paid
        val buyer = trade(phase = "PAYMENT_SENT", state = "BUYER_SEND_FAILED_PAYMENT_SENT_MSG") { isPaymentSent = false }
        assertEquals(Need.ResendPaymentSent, view(buyer).need)
        assertEquals(Step.Verifying, view(buyer).step)
        val seller = trade(phase = "PAYMENT_RECEIVED", state = "SELLER_SEND_FAILED_PAYMENT_RECEIVED_MSG", offer = iAmSeller) { isPaymentReceived = false }
        assertEquals(Need.ResendReceipt, view(seller).need)
    }

    @Test fun `a signed cancel can be repeated but no longer declined`() {
        for (mine in listOf("UNDEFINED", "REQUESTED")) {
            val v = view(trade(phase = "DEPOSITS_UNLOCKED") { isCancelSigned = true; sellerCancelState = "REQUESTED"; buyerCancelState = mine })
            assertEquals(Need.FinishCancel, v.need)
            assertFalse(v.canRequestCancel)
        }
        assertNotEquals(Need.FinishCancel, view(trade(phase = "DEPOSITS_UNLOCKED") { isCancelSigned = true; isPayoutPublished = true; isCanceled = true }).need)
    }

    @Test fun `cancelling needs both sides`() {
        val unlocked = "DEPOSITS_UNLOCKED"
        assertTrue(view(trade(phase = unlocked)).canRequestCancel)
        assertFalse(view(trade(phase = "PAYMENT_SENT")).canRequestCancel)
        assertFalse(view(trade(phase = unlocked, offer = offer().toBuilder().setBuyerSecurityDepositPct(0.0).build())).canRequestCancel)
        assertEquals(Need.AnswerCancel, view(trade(phase = unlocked) { sellerCancelState = "REQUESTED" }).need)
        assertEquals(Need.FinishCancel, view(trade(phase = unlocked) { sellerCancelState = "REQUESTED"; buyerCancelState = "REQUESTED" }).need)
        assertEquals(Need.Nothing, view(trade(phase = unlocked, offer = iAmSeller) { sellerCancelState = "REQUESTED"; buyerCancelState = "REQUESTED" }).need)
        assertEquals("Cancelling the trade", view(trade(phase = unlocked, offer = iAmSeller) { sellerCancelState = "REQUESTED"; buyerCancelState = "REQUESTED" }).headline)
        assertEquals(Need.AnswerCancel, view(trade(phase = unlocked, offer = iAmSeller) { buyerCancelState = "REQUESTED" }).need)
    }

    @Test fun `whoever was refused cannot ask again but still agree`() {
        val refused = view(trade(phase = "DEPOSITS_UNLOCKED") { buyerCancelState = "DECLINED" })
        assertFalse(refused.canRequestCancel)
        assertEquals(Need.SendPayment, refused.need)
        assertTrue(refused.explanation, "did not agree to cancel" in refused.explanation)
        assertEquals(Need.AnswerCancel, view(trade(phase = "DEPOSITS_UNLOCKED") { buyerCancelState = "DECLINED"; sellerCancelState = "REQUESTED" }).need)
    }

    @Test fun `payout wins over everything`() {
        val v = view(trade(phase = "DEPOSITS_UNLOCKED") { isPayoutPublished = true; isCanceled = true })
        assertTrue(v.finished)
        assertEquals(Need.Close, v.need)
        assertEquals("Trade cancelled", v.headline)
        assertEquals(Need.Nothing, view(trade(phase = "PAYMENT_RECEIVED") { isPayoutPublished = true }, Bucket.Closed).need)
    }

    @Test fun `the history tells outcomes apart by colour`() {
        fun tone(offer: haveno.proto.grpc.OfferInfo, change: TradeInfo.Builder.() -> Unit) =
            view(trade(phase = "PAYMENT_RECEIVED", offer = offer) { isPayoutPublished = true; change() }, Bucket.Closed).tone
        for (o in listOf(offer(), iAmSeller)) {
            assertEquals(Tone.Good, tone(o) {})
            assertEquals(Tone.Neutral, tone(o) { isCanceled = true })
            assertEquals(Tone.Warning, tone(o) { disputeState = "DISPUTE_CLOSED" })
        }
    }

    @Test fun `no deadline before the clock runs`() {
        assertNull(view(trade(phase = "DEPOSITS_UNLOCKED") { deadlineTime = 5 }).deadline)
        assertEquals(5L, view(trade(phase = "DEPOSITS_FINALIZED") { deadlineTime = 5 }).deadline)
    }
}
