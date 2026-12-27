package haveno.mobile.core.money

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/** Amounts are always atomic units (1 XMR = 10^12). Nothing here ever goes through a Double. */
object Xmr {
    const val ATOMIC = 1_000_000_000_000L

    fun toDecimal(atomic: Long): BigDecimal = BigDecimal.valueOf(atomic, 12)

    /** Shows at least 4 decimals and drops the rest only if they are zero, so a shown amount is always exact. */
    fun format(atomic: Long): String {
        val value = toDecimal(atomic).stripTrailingZeros()
        return value.setScale(maxOf(4, value.scale()), RoundingMode.UNNECESSARY).toPlainString()
    }

    /** Exact, without zeros at the end, for ranges and input fields. */
    fun plain(atomic: Long): String = toDecimal(atomic).stripTrailingZeros().toPlainString()

    /** For dense lists: at most 4 decimals, rounded down so a balance is never overstated. */
    fun short(atomic: Long): String {
        val value = toDecimal(atomic).setScale(4, RoundingMode.DOWN)
        return if (value.signum() == 0 && atomic != 0L) "<0.0001" else value.toPlainString()
    }

    /** Parses user input. Accepts comma or point as decimal separator, but not grouping, which would be ambiguous. */
    fun parse(text: String): Long? = decimal(text)?.let { value ->
        if (value.signum() < 0 || value.stripTrailingZeros().scale() > 12) null
        else runCatching { value.movePointRight(12).longValueExact() }.getOrNull()
    }

    fun decimal(text: String): BigDecimal? {
        val clean = text.trim().replace(',', '.')
        if (!Regex("""\d{1,12}(\.\d*)?|\.\d+""").matches(clean)) return null
        return clean.toBigDecimalOrNull()
    }
}

object Fiat {
    private val cryptoCodes = setOf("DAI", "USDT", "USDC", "BTC", "ETH", "LTC", "BCH", "DASH", "ZEC", "DOGE", "XRP", "ADA", "SOL", "TRX")

    fun isCrypto(code: String) = code.uppercase().substringBefore('-') in cryptoCodes

    /** Formats a decimal string from the daemon with digit grouping, keeping every digit it sent. */
    fun format(value: String): String {
        val number = value.toBigDecimalOrNull() ?: return value
        return format(number, number.scale().coerceAtLeast(0))
    }

    fun format(number: BigDecimal, decimals: Int): String =
        DecimalFormat("#,##0" + if (decimals > 0) "." + "0".repeat(decimals) else "", DecimalFormatSymbols(Locale.US))
            .apply { roundingMode = RoundingMode.HALF_UP }.format(number)

    /** Prices: enough digits to be meaningful for both JPY and BTC. */
    fun price(value: BigDecimal): String = when {
        value >= BigDecimal(1000) -> format(value, 0)
        value >= BigDecimal(10) -> format(value, 2)
        value >= BigDecimal.ONE -> format(value, 4)
        else -> format(value.stripTrailingZeros(), value.stripTrailingZeros().scale().coerceIn(4, 8))
    }

    fun price(value: String): String = value.toBigDecimalOrNull()?.let(::price) ?: value
}
