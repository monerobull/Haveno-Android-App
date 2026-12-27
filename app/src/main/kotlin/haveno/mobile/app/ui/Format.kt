package haveno.mobile.app.ui

import android.text.format.DateUtils
import haveno.mobile.core.money.Fiat
import haveno.mobile.core.money.Xmr
import haveno.proto.grpc.OfferInfo
import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun xmr(atomic: Long) = Xmr.format(atomic) + " XMR"

fun percent(fraction: Double, sign: Boolean = false): String =
    String.format(Locale.US, if (sign) "%+.2f" else "%.2f", fraction * 100 + 0.0).replace(Regex("\\.?0+$"), "").let { if (it == "+0" || it == "-0") "0" else it } + "%"

fun dateTime(millis: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

fun ago(millis: Long): String =
    if (System.currentTimeMillis() - millis < 60_000) "just now"
    else DateUtils.getRelativeTimeSpanString(millis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

fun remaining(until: Long): String {
    val minutes = (until - System.currentTimeMillis()) / 60_000
    return when {
        minutes < 0 -> "over"
        minutes < 60 -> "$minutes min left"
        minutes < 48 * 60 -> "${minutes / 60} h ${minutes % 60} min left"
        else -> "${minutes / 1440} days left"
    }
}

private val methodNames = mapOf(
    "BLOCK_CHAINS" to "Crypto", "F2F" to "Face to face", "SEPA" to "SEPA", "SEPA_INSTANT" to "SEPA Instant", "PAY_BY_MAIL" to "Pay by mail",
    "PAYPAL" to "PayPal", "CASH_APP" to "Cash App", "CASH_AT_ATM" to "Cash at ATM", "CASH_DEPOSIT" to "Cash deposit", "SWIFT" to "SWIFT",
    "US_POSTAL_MONEY_ORDER" to "US postal money order", "NATIONAL_BANK" to "National bank transfer", "SAME_BANK" to "Same bank transfer",
    "SPECIFIC_BANKS" to "Specific banks", "TRANSFERWISE" to "Wise", "TRANSFERWISE_USD" to "Wise USD", "ACH_TRANSFER" to "ACH transfer",
    "BLOCK_CHAINS_INSTANT" to "Crypto (instant)", "UPI" to "UPI", "BIZUM" to "Bizum", "PIX" to "Pix", "PAYSAFE" to "Paysafecard",
    "ALI_PAY" to "Alipay", "WECHAT_PAY" to "WeChat Pay", "AUSTRALIA_PAYID" to "PayID (Australia)", "INTERAC_E_TRANSFER" to "Interac e-Transfer",
)

fun methodName(id: String, custom: String = ""): String = custom.ifBlank {
    methodNames[id] ?: id.split('_').joinToString(" ") { part -> part.lowercase().replaceFirstChar { it.uppercase() } }
}

fun OfferInfo.method() = methodName(paymentMethodId, customPaymentMethodName)

/** "210 – 1,049 EUR", or one figure for a fixed amount. */
fun OfferInfo.volumeText(): String =
    (if (minVolume == volume || minVolume.isBlank()) Fiat.format(volume) else "${Fiat.format(minVolume)} – ${Fiat.format(volume)}") + " $counterCurrencyCode"

fun lostOffersTitle(count: Int) = if (count == 1) "Your offer is no longer online" else "$count of your offers are no longer online"

fun lostOffersText(offers: Collection<OfferInfo>): String =
    offers.joinToString("; ") { (if (it.direction == "BUY") "Buying " else "Selling ") + it.amountText() + " by " + it.method() } +
        ". Your node took ${if (offers.size == 1) "it" else "them"} down by itself. It does that when the funds set aside for an offer were used, " +
        "for example by a copy of the offer that was taken. Create a new one if you still want to trade."

fun OfferInfo.amountText(): String = (if (minAmount == amount) Xmr.plain(amount) else "${Xmr.plain(minAmount)} – ${Xmr.plain(amount)}") + " XMR"
