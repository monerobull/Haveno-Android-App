package haveno.mobile.core.offer

import haveno.mobile.core.money.Xmr
import haveno.mobile.core.trade.Side
import haveno.proto.grpc.OfferInfo
import java.math.BigDecimal
import java.math.RoundingMode

/** What a trade locks up or costs me. */
data class Funds(val tradeAmount: Long, val deposit: Long, val fee: Long) {
    val total: Long get() = tradeAmount + deposit + fee
}

object OfferMath {
    /** Limits the daemon enforces (haveno.core.xmr.wallet.Restrictions, v1.15.0). */
    const val MIN_TRADE_AMOUNT = Xmr.ATOMIC / 20
    const val MIN_DEPOSIT = Xmr.ATOMIC / 10
    const val MIN_DEPOSIT_PCT = 0.15
    const val MAX_DEPOSIT_PCT = 0.5
    const val MAX_EXTRA_INFO = 1500

    fun takerSide(offer: OfferInfo): Side = if (offer.direction == "BUY") Side.Seller else Side.Buyer
    fun hasNoBuyerDeposit(offer: OfferInfo) = offer.buyerSecurityDepositPct == 0.0
    fun isRange(offer: OfferInfo) = offer.minAmount != offer.amount

    fun deposit(amount: Long, pct: Double): Long = if (pct == 0.0) 0 else maxOf(portion(amount, pct), MIN_DEPOSIT)

    fun toTake(offer: OfferInfo, amount: Long): Funds = when (takerSide(offer)) {
        // without a deposit from the buyer, the maker pays the buyer's fee as well
        Side.Buyer -> if (hasNoBuyerDeposit(offer)) Funds(0, 0, 0)
        else Funds(0, deposit(amount, offer.buyerSecurityDepositPct), portion(amount, offer.takerFeePct))
        Side.Seller -> Funds(amount, deposit(amount, offer.sellerSecurityDepositPct), portion(amount, offer.takerFeePct))
    }

    fun toMake(side: Side, amount: Long, depositPct: Double, makerFeePct: Double): Funds =
        Funds(if (side == Side.Seller) amount else 0, deposit(amount, depositPct), portion(amount, makerFeePct))

    /**
     * How far the offer's price is from the market, as a fraction: 0.03 means XMR costs 3% more than the market.
     * The daemon's margin instead counts in the maker's favour, so its sign depends on the direction.
     */
    fun fromMarket(offer: OfferInfo, marketPrice: Double?): Double? = when {
        offer.useMarketBasedPrice -> fromMargin(offer.direction, offer.marketPriceMarginPct)
        marketPrice == null || marketPrice <= 0 -> null
        else -> offer.price.toDoubleOrNull()?.takeIf { it > 0 }?.let { it / marketPrice - 1 }
    }

    fun fromMargin(direction: String, margin: Double): Double = (if (direction == "BUY") -margin else margin) + 0.0
    fun toMargin(direction: String, fromMarket: Double): Double = (if (direction == "BUY") -fromMarket else fromMarket) + 0.0

    /** Traditional currencies are settled in whole units. */
    fun volume(amount: Long, price: BigDecimal, crypto: Boolean): BigDecimal =
        (Xmr.toDecimal(amount) * price).setScale(if (crypto) 8 else 0, RoundingMode.HALF_UP)

    /** The XMR amount for a volume, cut to 4 decimals like the daemon does for traditional currencies. */
    fun amountFor(volume: BigDecimal, price: BigDecimal, crypto: Boolean): Long =
        if (price.signum() <= 0) 0
        else volume.divide(price, if (crypto) 12 else 4, RoundingMode.HALF_UP).movePointRight(12).toLong()

    private fun portion(amount: Long, pct: Double): Long =
        (BigDecimal.valueOf(amount) * BigDecimal.valueOf(pct)).setScale(0, RoundingMode.DOWN).toLong()
}
