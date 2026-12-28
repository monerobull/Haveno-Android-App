package haveno.mobile.core.account

import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import haveno.mobile.core.text.mark
import haveno.mobile.core.text.tr
import protobuf.PaymentAccountPayload

/** [name] is the one in the message definition, [label] is for the user. */
data class PayloadField(val name: String, val label: String, val value: String)

/**
 * Lists the filled-in details of any payment account. Works from the message definition instead of a list of known
 * methods, so a method this app has never heard of still shows everything needed to pay.
 */
object PayloadFields {
    private val hidden = setOf("id", "payment_method_id", "max_trade_period", "exclude_from_json_data", "accepted_country_codes", "salt")

    private val labels = mapOf(
        "iban" to mark("IBAN"), "bic" to mark("BIC"), "ifsc" to mark("IFSC"), "clabe" to mark("CLABE"),
        "holder_name" to mark("Account holder"), "account_nr" to mark("Account number"), "email_or_mobile_nr" to mark("Email or mobile number"),
        "mobile_nr" to mark("Mobile number"), "holder_tax_id" to mark("Holder's tax ID"), "national_account_id" to mark("National account ID"),
        "email_or_mobile_nr_or_username" to mark("Email, mobile number or username"),
        "email_or_mobile_nr_or_cashtag" to mark("Email, mobile number or cashtag"),
        "extra_info" to mark("Notes from the trader"), "pix_key" to mark("Pix key"), "payid" to mark("PayID"), "virtual_payment_address" to mark("UPI address"),
    )

    fun of(payload: PaymentAccountPayload): List<PayloadField> = collect(payload)

    private fun collect(message: Message): List<PayloadField> = message.allFields.flatMap { (field, value) ->
        when {
            field.name in hidden || field.isMapField -> emptyList()
            field.isRepeated -> {
                val items = (value as List<*>)
                if (field.javaType == FieldDescriptor.JavaType.MESSAGE) items.flatMap { collect(it as Message) }
                else listOf(PayloadField(field.name, label(field.name), items.joinToString(", ")))
            }
            field.javaType == FieldDescriptor.JavaType.MESSAGE -> collect(value as Message)
            else -> value.toString().takeIf { it.isNotBlank() }?.let { listOf(PayloadField(field.name, label(field.name), it)) }.orEmpty()
        }
    }

    internal fun label(name: String): String = tr(labels[name.lowercase()]
        ?: name.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() })
}
