package haveno.mobile.core.trade

import haveno.mobile.core.text.Say
import haveno.mobile.core.text.say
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
    /** What the user can still do while the arbitrator looks at the trade, although nothing waits for it. [Need.Nothing] without a dispute. */
    val option: Need,
    val tone: Tone,
    private val title: Say,
    private val text: Say,
    val dispute: DisputePhase,
    val canRequestCancel: Boolean,
    val canOpenDispute: Boolean,
    /** Until when the trade has to be completed. Null until the deposits are final, because the daemon reports "now + period" before that. */
    val deadline: Long?,
) {
    val headline: String get() = title.toString()
    val explanation: String get() = text.toString()
    /** What the button of the trade does. */
    val action: Need get() = if (need == Need.Nothing) option else need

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
            val declined = if (myCancel != "DECLINED") Say("") else if (buyer) say("The seller did not agree to cancel, so the trade goes on. ") else say("The buyer did not agree to cancel, so the trade goes on. ")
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
            // The daemon takes both confirmations during a dispute, and the payout then ends it.
            val option = when {
                info.isPayoutPublished || bucket != Bucket.Open || dispute != DisputePhase.Opening && dispute != DisputePhase.Open -> Need.Nothing
                buyer && info.state == "BUYER_SEND_FAILED_PAYMENT_SENT_MSG" -> Need.ResendPaymentSent
                buyer && !markedSent && info.isDepositsUnlocked && info.hasValidDepositAmounts && !info.isCancelSigned -> Need.SendPayment
                !buyer && info.state == "SELLER_SEND_FAILED_PAYMENT_RECEIVED_MSG" -> Need.ResendReceipt
                !buyer && markedSent && !markedReceived -> Need.ConfirmReceipt
                else -> Need.Nothing
            }
            val optionText = when (option) {
                Need.SendPayment -> say(" If you have already sent the payment, you can still confirm it here.")
                Need.ResendPaymentSent -> say(" Your message that you paid was not delivered yet. You can send it again.")
                Need.ConfirmReceipt -> say(" If the money has arrived in your account, you can still release the XMR here. That ends the dispute.")
                Need.ResendReceipt -> say(" Your confirmation was not delivered yet. You can send it again.")
                else -> if (markedReceived) say(" The payment is confirmed, so the dispute ends as soon as the XMR is paid out.") else Say("")
            }
            var tone = Tone.Neutral
            val headline: Say
            val explanation: Say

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
                        info.isPayoutUnlocked -> say("The XMR is in your wallet and can be spent.")
                        info.isPayoutConfirmed -> say("The payout is confirmed and unlocks after 10 confirmations, about 20 minutes.")
                        else -> say("The payout is on its way and unlocks after 10 confirmations, about 20 minutes.")
                    }
                    when {
                        info.isCanceled -> { headline = say("Trade cancelled"); explanation = say("Both sides agreed to cancel and the deposits were returned. {0}", arriving) }
                        // a seller who confirmed the payment paid it out without the arbitrator
                        dispute == DisputePhase.Decided && !markedReceived -> { headline = say("Settled by the arbitrator"); explanation = say("The arbitrator's decision has been paid out. {0}", arriving) }
                        dispute != DisputePhase.None && !markedReceived -> { headline = say("Paid out"); explanation = arriving }
                        buyer -> { headline = say("You received your XMR"); explanation = arriving }
                        else -> { headline = say("Trade completed"); explanation = say("You were paid and your deposit is returned. {0}", arriving) }
                    }
                }
                bucket == Bucket.Failed -> {
                    tone = Tone.Problem
                    headline = say("Trade failed")
                    explanation = if (info.isDepositsPublished) {
                        say("Something went wrong after the deposits were made. Funds may still be locked in this trade. Keep this app and its data, and contact support with the trade ID.")
                    } else {
                        say("The trade could not be opened. Your funds were not locked.")
                    }
                }
                dispute == DisputePhase.Opening -> {
                    tone = Tone.Warning
                    headline = say("Contacting the arbitrator")
                    explanation = say("Your request is being delivered. The trade is paused; do not send any payment now.") + optionText
                }
                dispute == DisputePhase.Open -> {
                    tone = Tone.Warning
                    headline = say("With the arbitrator")
                    explanation = say("An arbitrator is reviewing this trade and decides who gets the funds. Check the arbitrator chat and answer questions there.") + optionText
                }
                dispute == DisputePhase.Decided -> {
                    tone = Tone.Warning
                    step = Step.Payout
                    headline = say("The arbitrator has decided")
                    explanation = say("The payout is being prepared. This can take a while if the other side is offline.")
                }
                // Signed, but the payout is not out: publishing it is under way or failed, and only this call can repeat it.
                cancelOpen && buyer && info.isCancelSigned -> {
                    need = Need.FinishCancel
                    tone = Tone.Warning
                    headline = say("Cancelling the trade")
                    explanation = say("You agreed to cancel and the deposits go back. Do not send the payment. If this does not change within a few minutes, finish it again.")
                }
                cancelOpen && info.isDepositsUnlocked && peerCancel == REQUESTED && (buyer || myCancel != REQUESTED) -> {
                    tone = Tone.Action
                    if (myCancel == REQUESTED) {
                        need = Need.FinishCancel
                        headline = say("Finish cancelling")
                        explanation = say("The seller agreed to cancel. Finish it to get your deposit back. Do not send the payment.")
                    } else {
                        need = Need.AnswerCancel
                        headline = if (buyer) say("The seller wants to cancel") else say("The buyer wants to cancel")
                        explanation = if (buyer) say("If you agree, the trade ends and both sides get their funds back. If you already sent the money, do not agree.")
                            else say("If you agree, the trade ends and both sides get their funds back.")
                    }
                }
                markedReceived -> when {
                    info.state == "SELLER_SEND_FAILED_PAYMENT_RECEIVED_MSG" && !buyer -> {
                        need = Need.ResendReceipt; tone = Tone.Warning
                        headline = say("The buyer could not be reached")
                        explanation = say("Your confirmation was not delivered yet. The app keeps trying, or you can retry now.")
                    }
                    else -> {
                        headline = if (buyer) say("The seller confirmed your payment") else say("You confirmed the payment")
                        explanation = say("The payout is being created. Nothing left for you to do.")
                    }
                }
                markedSent && !buyer -> {
                    need = Need.ConfirmReceipt; tone = Tone.Action
                    headline = say("Check that the money arrived")
                    explanation = say("The buyer says they sent {0} {1} by {2}. Look in your own account, not at messages or screenshots. Then release the XMR.", volume(info), currency, method)
                }
                markedSent -> when (info.state) {
                    "BUYER_SEND_FAILED_PAYMENT_SENT_MSG" -> {
                        need = Need.ResendPaymentSent; tone = Tone.Warning
                        headline = say("The seller could not be reached")
                        explanation = say("Your message that you paid was not delivered yet. The app keeps trying, or you can retry now. Do not pay again.")
                    }
                    "BUYER_STORED_IN_MAILBOX_PAYMENT_SENT_MSG" -> {
                        headline = say("Waiting for the seller")
                        explanation = say("The seller is offline. They will see that you paid when they come back.")
                    }
                    else -> {
                        headline = say("Waiting for the seller")
                        explanation = say("The seller knows you paid and has to check their account. You then get the XMR.")
                    }
                }
                info.isDepositsUnlocked -> when {
                    myCancel == REQUESTED && peerCancel == REQUESTED -> {
                        tone = Tone.Warning
                        headline = say("Cancelling the trade")
                        explanation = say("You both agreed to cancel. The buyer has to finish it in their app, then both sides get their funds back.")
                    }
                    myCancel == REQUESTED -> {
                        tone = Tone.Warning
                        headline = say("You asked to cancel")
                        explanation = if (buyer) say("Waiting for the seller to agree. Do not send the payment meanwhile.")
                        else say("Waiting for the buyer to agree. If they pay instead, the trade goes on.")
                    }
                    buyer && !info.hasValidDepositAmounts -> {
                        tone = Tone.Problem
                        headline = say("Do not pay yet")
                        explanation = say("The seller's deposit could not be verified. Wait a few minutes; if this stays, open a dispute instead of paying.")
                    }
                    buyer -> {
                        need = Need.SendPayment; tone = Tone.Action
                        headline = say("Send {0} {1}", volume(info), currency)
                        explanation = declined + say("The XMR is locked and waiting for you. Pay by {0} using the details below, then confirm here.", method)
                    }
                    else -> {
                        headline = say("Waiting for the buyer to pay")
                        explanation = declined + say("The buyer now sends you {0} {1} by {2}. You will be told when they say it is sent.", volume(info), currency, method)
                    }
                }
                info.isDepositsPublished -> {
                    headline = if (info.isDepositsConfirmed) say("Deposits are unlocking") else say("Deposits are confirming")
                    explanation = if (buyer) say("Monero needs 10 confirmations, about 20 minutes. Do not send any money before that.")
                        else say("Monero needs 10 confirmations, about 20 minutes. The buyer pays after that.")
                }
                info.phase == "DEPOSIT_REQUESTED" -> {
                    headline = say("Publishing the deposits")
                    explanation = say("Both deposits are being sent to the blockchain.")
                    if (info.state == "PUBLISH_DEPOSIT_TX_REQUEST_FAILED" || info.state == "SEND_FAILED_PUBLISH_DEPOSIT_TX_REQUEST") tone = Tone.Warning
                }
                else -> {
                    headline = say("Opening the trade")
                    explanation = say("Both sides and the arbitrator are setting up the shared wallet. Keep the app open; this takes a minute or two.")
                }
            }

            return TradeView(
                side = side,
                isMaker = info.offer.isMyOffer,
                step = step,
                finished = finished,
                need = need,
                option = option,
                tone = tone,
                title = headline,
                text = explanation,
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
