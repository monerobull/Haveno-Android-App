package haveno.mobile.core.trade

import haveno.proto.grpc.TradeInfo

enum class Side { Buyer, Seller }

/** The five things that happen in every trade, in order. */
enum class Step { Opening, Confirming, Payment, Verifying, Payout }

/** What the user has to do for the trade to move on. */
enum class Need {
    Nothing,
    /** Buyer: send the money, then say so. */
    SendPayment,
    /** Buyer: the "payment sent" message did not reach the seller. */
    ResendPaymentSent,
    /** Seller: check the money arrived, then release the XMR. */
    ConfirmReceipt,
    /** Seller: the release did not reach the buyer. */
    ResendReceipt,
    /** The peer wants to cancel. */
    AnswerCancel,
    /** Both agreed to cancel; the buyer has to finish it. */
    FinishCancel,
    /** Paid out; can be moved to history. */
    Close,
}

enum class Tone { Neutral, Action, Good, Warning, Problem }

enum class DisputePhase { None, Opening, Open, Decided }

/** Everything the UI shows about a trade's progress, derived in one place from the daemon's raw state. */
data class TradeView(
    val side: Side,
    val isMaker: Boolean,
    val step: Step,
    /** True once the current [step] has nothing left to do. Only possible for the last step. */
    val finished: Boolean,
    val need: Need,
    val tone: Tone,
    val headline: String,
    val explanation: String,
    val dispute: DisputePhase,
    val canRequestCancel: Boolean,
    val canOpenDispute: Boolean,
    /** Until when the trade has to be completed. Null until the deposits are final, because the daemon reports "now + period" before that. */
    val deadline: Long?,
) {
    companion object {
        fun mySide(info: TradeInfo): Side {
            val makerBuys = info.offer.direction == "BUY"
            return if (makerBuys == info.offer.isMyOffer) Side.Buyer else Side.Seller
        }

        fun of(info: TradeInfo, bucket: Bucket): TradeView {
            val side = mySide(info)
            val buyer = side == Side.Buyer
            val currency = info.offer.counterCurrencyCode
            val method = info.offer.paymentMethodShortName.ifBlank { info.offer.paymentMethodId }
            val myCancel = if (buyer) info.buyerCancelState else info.sellerCancelState
            val peerCancel = if (buyer) info.sellerCancelState else info.buyerCancelState
            val declined = if (myCancel == "DECLINED") "The ${if (buyer) "seller" else "buyer"} did not agree to cancel, so the trade goes on. " else ""
            val noDepositFromBuyer = info.offer.buyerSecurityDepositPct == 0.0
            val markedSent = info.phase == "PAYMENT_SENT" || info.phase == "PAYMENT_RECEIVED"
            val markedReceived = info.phase == "PAYMENT_RECEIVED"
            val dispute = when (info.disputeState) {
                "", "NO_DISPUTE" -> DisputePhase.None
                "DISPUTE_PREPARING", "DISPUTE_REQUESTED" -> DisputePhase.Opening
                "DISPUTE_CLOSED", "MEDIATION_CLOSED", "REFUND_REQUEST_CLOSED" -> DisputePhase.Decided
                else -> DisputePhase.Open
            }
            val cancelOpen = !noDepositFromBuyer && !markedSent && !info.isPayoutPublished && dispute == DisputePhase.None && bucket == Bucket.Open

            var step = when {
                info.isPayoutPublished || markedReceived -> Step.Payout
                markedSent -> Step.Verifying
                info.isDepositsUnlocked -> Step.Payment
                info.isDepositsPublished -> Step.Confirming
                else -> Step.Opening
            }
            var finished = false
            var need = Need.Nothing
            var tone = Tone.Neutral
            val headline: String
            val explanation: String

            when {
                info.isPayoutPublished -> {
                    finished = true
                    need = if (bucket == Bucket.Open) Need.Close else Need.Nothing
                    // only a trade that went as planned is good news; the history is read by these colours
                    tone = when {
                        info.isCanceled -> Tone.Neutral
                        dispute != DisputePhase.None -> Tone.Warning
                        else -> Tone.Good
                    }
                    val arriving = when {
                        info.isPayoutUnlocked -> "The XMR is in your wallet and can be spent."
                        info.isPayoutConfirmed -> "The payout is confirmed and unlocks after 10 confirmations, about 20 minutes."
                        else -> "The payout is on its way and unlocks after 10 confirmations, about 20 minutes."
                    }
                    when {
                        info.isCanceled -> { headline = "Trade cancelled"; explanation = "Both sides agreed to cancel and the deposits were returned. $arriving" }
                        dispute == DisputePhase.Decided -> { headline = "Settled by the arbitrator"; explanation = "The arbitrator's decision has been paid out. $arriving" }
                        dispute != DisputePhase.None -> { headline = "Paid out"; explanation = arriving }
                        buyer -> { headline = "You received your XMR"; explanation = arriving }
                        else -> { headline = "Trade completed"; explanation = "You were paid and your deposit is returned. $arriving" }
                    }
                }
                bucket == Bucket.Failed -> {
                    tone = Tone.Problem
                    headline = "Trade failed"
                    explanation = if (info.isDepositsPublished) {
                        "Something went wrong after the deposits were made. Funds may still be locked in this trade. Keep this app and its data, and contact support with the trade ID."
                    } else {
                        "The trade could not be opened. Your funds were not locked."
                    }
                }
                dispute == DisputePhase.Opening -> {
                    tone = Tone.Warning
                    headline = "Contacting the arbitrator"
                    explanation = "Your request is being delivered. The trade is paused; do not send any payment now."
                }
                dispute == DisputePhase.Open -> {
                    tone = Tone.Warning
                    headline = "With the arbitrator"
                    explanation = "An arbitrator is reviewing this trade and decides who gets the funds. Check the arbitrator chat and answer questions there."
                }
                dispute == DisputePhase.Decided -> {
                    tone = Tone.Warning
                    step = Step.Payout
                    headline = "The arbitrator has decided"
                    explanation = "The payout is being prepared. This can take a while if the other side is offline."
                }
                // Signed, but the payout is not out: publishing it is under way or failed, and only this call can repeat it.
                cancelOpen && buyer && info.isCancelSigned -> {
                    need = Need.FinishCancel
                    tone = Tone.Warning
                    headline = "Cancelling the trade"
                    explanation = "You agreed to cancel and the deposits go back. Do not send the payment. If this does not change within a few minutes, finish it again."
                }
                cancelOpen && info.isDepositsUnlocked && peerCancel == REQUESTED && (buyer || myCancel != REQUESTED) -> {
                    tone = Tone.Action
                    if (myCancel == REQUESTED) {
                        need = Need.FinishCancel
                        headline = "Finish cancelling"
                        explanation = "The seller agreed to cancel. Finish it to get your deposit back. Do not send the payment."
                    } else {
                        need = Need.AnswerCancel
                        headline = if (buyer) "The seller wants to cancel" else "The buyer wants to cancel"
                        explanation = "If you agree, the trade ends and both sides get their funds back." +
                            if (buyer) " If you already sent the money, do not agree." else ""
                    }
                }
                markedReceived -> when {
                    info.state == "SELLER_SEND_FAILED_PAYMENT_RECEIVED_MSG" && !buyer -> {
                        need = Need.ResendReceipt; tone = Tone.Warning
                        headline = "The buyer could not be reached"
                        explanation = "Your confirmation was not delivered yet. The app keeps trying, or you can retry now."
                    }
                    else -> {
                        headline = if (buyer) "The seller confirmed your payment" else "You confirmed the payment"
                        explanation = "The payout is being created. Nothing left for you to do."
                    }
                }
                markedSent && !buyer -> {
                    need = Need.ConfirmReceipt; tone = Tone.Action
                    headline = "Check that the money arrived"
                    explanation = "The buyer says they sent ${volume(info)} $currency by $method. Look in your own account, not at messages or screenshots. Then release the XMR."
                }
                markedSent -> when (info.state) {
                    "BUYER_SEND_FAILED_PAYMENT_SENT_MSG" -> {
                        need = Need.ResendPaymentSent; tone = Tone.Warning
                        headline = "The seller could not be reached"
                        explanation = "Your message that you paid was not delivered yet. The app keeps trying, or you can retry now. Do not pay again."
                    }
                    "BUYER_STORED_IN_MAILBOX_PAYMENT_SENT_MSG" -> {
                        headline = "Waiting for the seller"
                        explanation = "The seller is offline. They will see that you paid when they come back."
                    }
                    else -> {
                        headline = "Waiting for the seller"
                        explanation = "The seller knows you paid and has to check their account. You then get the XMR."
                    }
                }
                info.isDepositsUnlocked -> when {
                    myCancel == REQUESTED && peerCancel == REQUESTED -> {
                        tone = Tone.Warning
                        headline = "Cancelling the trade"
                        explanation = "You both agreed to cancel. The buyer has to finish it in their app, then both sides get their funds back."
                    }
                    myCancel == REQUESTED -> {
                        tone = Tone.Warning
                        headline = "You asked to cancel"
                        explanation = if (buyer) "Waiting for the seller to agree. Do not send the payment meanwhile."
                        else "Waiting for the buyer to agree. If they pay instead, the trade goes on."
                    }
                    buyer && !info.hasValidDepositAmounts -> {
                        tone = Tone.Problem
                        headline = "Do not pay yet"
                        explanation = "The seller's deposit could not be verified. Wait a few minutes; if this stays, open a dispute instead of paying."
                    }
                    buyer -> {
                        need = Need.SendPayment; tone = Tone.Action
                        headline = "Send ${volume(info)} $currency"
                        explanation = declined + "The XMR is locked and waiting for you. Pay by $method using the details below, then confirm here."
                    }
                    else -> {
                        headline = "Waiting for the buyer to pay"
                        explanation = declined + "The buyer now sends you ${volume(info)} $currency by $method. You will be told when they say it is sent."
                    }
                }
                info.isDepositsPublished -> {
                    headline = if (info.isDepositsConfirmed) "Deposits are unlocking" else "Deposits are confirming"
                    explanation = "Monero needs 10 confirmations, about 20 minutes. " +
                        if (buyer) "Do not send any money before that." else "The buyer pays after that."
                }
                info.phase == "DEPOSIT_REQUESTED" -> {
                    headline = "Publishing the deposits"
                    explanation = "Both deposits are being sent to the blockchain."
                    if (info.state == "PUBLISH_DEPOSIT_TX_REQUEST_FAILED" || info.state == "SEND_FAILED_PUBLISH_DEPOSIT_TX_REQUEST") tone = Tone.Warning
                }
                else -> {
                    headline = "Opening the trade"
                    explanation = "Both sides and the arbitrator are setting up the shared wallet. Keep the app open; this takes a minute or two."
                }
            }

            return TradeView(
                side = side,
                isMaker = info.offer.isMyOffer,
                step = step,
                finished = finished,
                need = need,
                tone = tone,
                headline = headline,
                explanation = explanation,
                dispute = dispute,
                canRequestCancel = cancelOpen && info.isDepositsUnlocked && // the daemon lets everyone ask only once
                    myCancel in setOf("", "UNDEFINED") && peerCancel != REQUESTED && !info.isCancelSigned,
                canOpenDispute = bucket == Bucket.Open && dispute == DisputePhase.None && info.isDepositsPublished && !info.isPayoutPublished,
                deadline = info.deadlineTime.takeIf { it > 0 && info.isDepositsFinalized && !info.isPayoutPublished && bucket == Bucket.Open && dispute == DisputePhase.None },
            )
        }

        private fun volume(info: TradeInfo) = haveno.mobile.core.money.Fiat.format(info.tradeVolume)

        private const val REQUESTED = "REQUESTED"
    }
}
