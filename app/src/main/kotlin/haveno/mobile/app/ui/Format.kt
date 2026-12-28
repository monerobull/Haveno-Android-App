package haveno.mobile.app.ui

import android.icu.text.RelativeDateTimeFormatter
import haveno.mobile.app.data.Tongue
import haveno.mobile.core.money.Fiat
import haveno.mobile.core.money.Xmr
import haveno.mobile.core.text.mark
import haveno.mobile.core.text.tr
import haveno.proto.grpc.OfferInfo
import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun xmr(atomic: Long) = Xmr.format(atomic) + " XMR"

fun percent(fraction: Double, sign: Boolean = false): String =
    String.format(Locale.US, if (sign) "%+.2f" else "%.2f", fraction * 100 + 0.0).replace(Regex("\\.?0+$"), "").let { if (it == "+0" || it == "-0") "0" else it } + "%"

fun dateTime(millis: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Tongue.dates).format(Date(millis))
fun dates(): DateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM, Tongue.dates)

fun ago(millis: Long): String =
    ((System.currentTimeMillis() - millis) / 60_000).let { minutes ->
        fun past(n: Long, unit: RelativeDateTimeFormatter.RelativeUnit) = RelativeDateTimeFormatter.getInstance(Tongue.now.locale).format(n.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
        when {
            minutes < 1 -> tr("just now")
            minutes < 60 -> past(minutes, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
            minutes < 48 * 60 -> past(minutes / 60, RelativeDateTimeFormatter.RelativeUnit.HOURS)
            else -> past(minutes / 1440, RelativeDateTimeFormatter.RelativeUnit.DAYS)
        }
    }

fun remaining(until: Long): String {
    val minutes = (until - System.currentTimeMillis()) / 60_000
    return when {
        minutes < 0 -> tr("over")
        minutes < 60 -> tr("{0} min left", minutes)
        minutes < 48 * 60 -> tr("{0} h {1} min left", minutes / 60, minutes % 60)
        else -> tr("{0} days left", minutes / 1440)
    }
}

private val methodNames = mapOf(
    "BLOCK_CHAINS" to mark("Crypto"), "F2F" to mark("Face to face"), "SEPA" to mark("SEPA"), "SEPA_INSTANT" to mark("SEPA Instant"), "PAY_BY_MAIL" to mark("Pay by mail"),
    "PAYPAL" to mark("PayPal"), "CASH_APP" to mark("Cash App"), "CASH_AT_ATM" to mark("Cash at ATM"), "CASH_DEPOSIT" to mark("Cash deposit"), "SWIFT" to mark("SWIFT"),
    "US_POSTAL_MONEY_ORDER" to mark("US postal money order"), "NATIONAL_BANK" to mark("National bank transfer"), "SAME_BANK" to mark("Same bank transfer"),
    "SPECIFIC_BANKS" to mark("Specific banks"), "TRANSFERWISE" to mark("Wise"), "TRANSFERWISE_USD" to mark("Wise USD"), "ACH_TRANSFER" to mark("ACH transfer"),
    "BLOCK_CHAINS_INSTANT" to mark("Crypto (instant)"), "UPI" to mark("UPI"), "BIZUM" to mark("Bizum"), "PIX" to mark("Pix"), "PAYSAFE" to mark("Paysafecard"),
    "ALI_PAY" to mark("Alipay"), "WECHAT_PAY" to mark("WeChat Pay"), "AUSTRALIA_PAYID" to mark("PayID (Australia)"), "INTERAC_E_TRANSFER" to mark("Interac e-Transfer"),
)

fun methodName(id: String, custom: String = ""): String = custom.ifBlank {
    tr(methodNames[id] ?: id.split('_').joinToString(" ") { part -> part.lowercase().replaceFirstChar { it.uppercase() } })
}

fun OfferInfo.method() = methodName(paymentMethodId, customPaymentMethodName)

/** "210 – 1,049 EUR", or one figure for a fixed amount. */
fun OfferInfo.volumeText(): String =
    (if (minVolume == volume || minVolume.isBlank()) Fiat.format(volume) else "${Fiat.format(minVolume)} – ${Fiat.format(volume)}") + " $counterCurrencyCode"

/** "Buying 0.5 XMR" */
fun trading(buying: Boolean, amount: String) = if (buying) tr("Buying {0}", amount) else tr("Selling {0}", amount)

fun passwordLostTitle() = tr("Write down your seed words now")

fun passwordLostText() = tr("This phone can no longer read the saved password of your Haveno account. After a restart Haveno will ask for it, and without it your account stays locked. Unless you wrote the password down, save your seed words and finish open trades before you stop Haveno or restart the phone. The seed words bring back your money, but not payment accounts or what is locked in trades.")

fun lostOffersTitle(count: Int) = if (count == 1) tr("Your offer is no longer online") else tr("{0} of your offers are no longer online", count)

fun lostOffersText(offers: Collection<OfferInfo>): String =
    offers.joinToString("; ") { if (it.direction == "BUY") tr("Buying {0} by {1}", it.amountText(), it.method()) else tr("Selling {0} by {1}", it.amountText(), it.method()) }.let { list ->
        if (offers.size == 1) tr("{0}. Your node took it down by itself. It does that when the funds set aside for an offer were used, for example by a copy of the offer that was taken. Create a new one if you still want to trade.", list)
        else tr("{0}. Your node took them down by itself. It does that when the funds set aside for an offer were used, for example by a copy of the offer that was taken. Create new ones if you still want to trade.", list)
    }

fun OfferInfo.amountText(): String = (if (minAmount == amount) Xmr.plain(amount) else "${Xmr.plain(minAmount)} – ${Xmr.plain(amount)}") + " XMR"
