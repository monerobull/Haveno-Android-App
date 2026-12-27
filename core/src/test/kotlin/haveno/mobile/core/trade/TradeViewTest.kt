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
