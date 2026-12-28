package haveno.mobile.core.account

import haveno.proto.grpc.CreateCryptoCurrencyPaymentAccountRequest
import protobuf.PaymentAccountForm
import protobuf.PaymentAccountFormField
import protobuf.PaymentAccountFormField.Component
import protobuf.PaymentAccountFormField.FieldId

/** The values the user typed into a payment account form the daemon described. */
data class PaymentForm(val template: PaymentAccountForm, val values: Map<FieldId, String>, val errors: Map<FieldId, String> = emptyMap()) {

    // the daemon's salt field is generated, not something to ask for
    val fields: List<PaymentAccountFormField> get() = template.fieldsList.filter { it.id != FieldId.SALT }

    fun value(id: FieldId): String = values[id].orEmpty()
    fun with(id: FieldId, value: String) = copy(values = values + (id to value), errors = errors - id)
    fun withError(id: FieldId, error: String?) = copy(errors = if (error == null) errors - id else errors + (id to error))

    fun isRequired(field: PaymentAccountFormField): Boolean {
        if (field.hasRequired()) return field.required
        val countries = field.requiredForCountriesList
        val triggers = field.requiredIfAnyFieldHasValueList
        if (countries.isEmpty() && triggers.isEmpty()) return field.minLength > 0 || field.id in alwaysRequired
        val country = listOf(FieldId.COUNTRY, FieldId.BANK_COUNTRY_CODE).map(::value).firstOrNull { it.isNotBlank() }
        return country in countries || triggers.any { value(it).isNotBlank() }
    }

    val missing: List<PaymentAccountFormField> get() = fields.filter { isRequired(it) && value(it.id).isBlank() }

    /** Fills in the account's name, which only its owner sees, from the method and the first thing typed. */
    fun named(method: String): PaymentForm {
        if (value(FieldId.ACCOUNT_NAME).isNotBlank()) return this
        val detail = fields.firstOrNull { it.id != FieldId.ACCOUNT_NAME && it.component !in setOf(Component.SELECT_ONE, Component.SELECT_MULTIPLE) && value(it.id).isNotBlank() }
        val shown = detail?.let { value(it.id).trim().lineSequence().first() }.orEmpty()
        return with(FieldId.ACCOUNT_NAME, "$method ${if (shown.length > 24) shown.take(10) + "…" + shown.takeLast(6) else shown}".trim())
    }

    fun toProto(): PaymentAccountForm = template.toBuilder().apply {
        for (i in 0 until fieldsCount) values[getFields(i).id]?.let { getFieldsBuilder(i).value = it.trim() }
    }.build()

    /**
     * The filled-in form for normal crypto accounts as a request for an instant one. Here the daemon refuses a name that is taken, and
     * coins can share an address, so a name made from [method] also has the coin in it.
     */
    fun toInstantCrypto(method: String): CreateCryptoCurrencyPaymentAccountRequest {
        val coin = value(FieldId.TRADE_CURRENCIES).trim()
        return CreateCryptoCurrencyPaymentAccountRequest.newBuilder().setAccountName(named("$method $coin").value(FieldId.ACCOUNT_NAME).trim())
            .setCurrencyCode(coin).setAddress(value(FieldId.ADDRESS).trim()).setTradeInstant(true).build()
    }

    companion object {
        private val alwaysRequired = setOf(FieldId.ACCOUNT_NAME, FieldId.TRADE_CURRENCIES)

        fun from(template: PaymentAccountForm): PaymentForm = PaymentForm(
            template,
            template.fieldsList.mapNotNull { field ->
                val preset = when {
                    field.value.isNotEmpty() -> field.value
                    // most people accept the whole SEPA area; it is easier to uncheck than to tick 36 countries
                    field.id == FieldId.ACCEPTED_COUNTRY_CODES ->
                        (field.supportedSepaEuroCountriesList + field.supportedSepaNonEuroCountriesList).ifEmpty { field.supportedCountriesList }.joinToString(",") { it.code }
                    field.id == FieldId.TRADE_CURRENCIES && field.supportedCurrenciesCount == 1 -> field.getSupportedCurrencies(0).code
                    else -> return@mapNotNull null
                }
                field.id to preset
            }.toMap(),
        )

        fun selected(value: String): List<String> = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }
}
