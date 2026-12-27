package haveno.mobile.core.trade

import protobuf.ChatMessage

/** Something about a trade the user should hear about, worked out by comparing what we knew with what the daemon says now. */
sealed interface TradeEvent {
    val tradeId: String

    /** The trade reached a point worth telling the user about. */
    data class Progress(override val tradeId: String, val view: TradeView) : TradeEvent
    data class OfferTaken(override val tradeId: String) : TradeEvent
    data class Message(override val tradeId: String, val message: ChatMessage, val fromArbitrator: Boolean) : TradeEvent
    data class HalfTimeLeft(override val tradeId: String, val view: TradeView) : TradeEvent
    /** The daemon took one of my offers down by itself. */
    data class OfferLost(override val tradeId: String) : TradeEvent
    /** The daemon stopped listing a trade that had money in it. */
    data class Vanished(override val tradeId: String) : TradeEvent
}

internal fun eventsBetween(before: TradeRecord?, after: TradeRecord): List<TradeEvent> {
    val id = after.id
    val now = after.view
    if (before == null) {
        return buildList {
            if (after.info.offer.isMyOffer && after.bucket == Bucket.Open) add(TradeEvent.OfferTaken(id))
            else if (now.need != Need.Nothing && now.need != Need.Close) add(TradeEvent.Progress(id, now))
        }
    }
    val was = before.view
    return buildList {
        val worthTelling = now.headline != was.headline && (
            now.need != was.need && now.need != Need.Nothing && now.need != Need.Close ||
                now.finished && !was.finished ||
                now.dispute != was.dispute ||
                now.tone == Tone.Problem ||
                now.step == Step.Payout && was.step != Step.Payout && now.side == Side.Buyer
            )
        if (worthTelling) add(TradeEvent.Progress(id, now))
        val waitingForMe = now.need == Need.SendPayment || now.need == Need.ConfirmReceipt
        if (waitingForMe && before.info.periodState == "FIRST_HALF" && after.info.periodState != "FIRST_HALF") add(TradeEvent.HalfTimeLeft(id, now))
    }
}
