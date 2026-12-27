package haveno.mobile.core.account

import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import protobuf.PaymentAccountPayload

data class PayloadField(val label: String, val value: String)

/**
 * Lists the filled-in details of any payment account. Works from the message definition instead of a list of known
 * methods, so a method this app has never heard of still shows everything needed to pay.
 */
object PayloadFields {
    private val hidden = setOf("id", "payment_method_id", "max_trade_period", "exclude_from_json_data", "accepted_country_codes", "salt")

    private val labels = mapOf(
        "iban" to "IBAN", "bic" to "BIC", "ifsc" to "IFSC", "clabe" to "CLABE",
        "holder_name" to "Account holder", "account_nr" to "Account number", "email_or_mobile_nr" to "Email or mobile number",
        "mobile_nr" to "Mobile number", "holder_tax_id" to "Holder's tax ID", "national_account_id" to "National account ID",
        "email_or_mobile_nr_or_username" to "Email, mobile number or username",
        "email_or_mobile_nr_or_cashtag" to "Email, mobile number or cashtag",
        "extra_info" to "Notes from the trader", "pix_key" to "Pix key", "payid" to "PayID", "virtual_payment_address" to "UPI address",
    )

    fun of(payload: PaymentAccountPayload): List<PayloadField> = collect(payload)

    private fun collect(message: Message): List<PayloadField> = message.allFields.flatMap { (field, value) ->
        when {
            field.name in hidden || field.isMapField -> emptyList()
            field.isRepeated -> {
                val items = (value as List<*>)
                if (field.javaType == FieldDescriptor.JavaType.MESSAGE) items.flatMap { collect(it as Message) }
                else listOf(PayloadField(label(field.name), items.joinToString(", ")))
            }
            field.javaType == FieldDescriptor.JavaType.MESSAGE -> collect(value as Message)
            else -> value.toString().takeIf { it.isNotBlank() }?.let { listOf(PayloadField(label(field.name), it)) }.orEmpty()
        }
    }

    internal fun label(name: String): String = labels[name.lowercase()]
        ?: name.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
}
