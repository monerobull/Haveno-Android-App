package haveno.mobile.core.account

import org.junit.Assert.assertEquals
import org.junit.Test
import protobuf.PaymentAccountForm
import protobuf.PaymentAccountFormField
import protobuf.PaymentAccountFormField.Component
import protobuf.PaymentAccountFormField.FieldId

class AccountNameTest {
    private fun field(id: FieldId, component: Component = Component.TEXT) = PaymentAccountFormField.newBuilder().setId(id).setComponent(component).build()
    private val form = PaymentForm(
        PaymentAccountForm.newBuilder().addAllFields(listOf(field(FieldId.ACCOUNT_NAME), field(FieldId.TRADE_CURRENCIES, Component.SELECT_MULTIPLE), field(FieldId.USERNAME))).build(),
        mapOf(FieldId.TRADE_CURRENCIES to "EUR"),
    )

    @Test fun `an empty name is made from the method and the first detail`() {
        assertEquals("Revolut", form.named("Revolut").value(FieldId.ACCOUNT_NAME))
        assertEquals("Revolut me_example", form.with(FieldId.USERNAME, " me_example ").named("Revolut").value(FieldId.ACCOUNT_NAME))
        assertEquals("Bitcoin bc1qxxxxxx…yyyyyy", form.with(FieldId.USERNAME, "bc1qxxxxxxxxxxxxxxxxxxxxxxxxyyyyyy").named("Bitcoin").value(FieldId.ACCOUNT_NAME))
    }

    @Test fun `an instant crypto account has the coin in its name`() {
        val crypto = PaymentForm(PaymentAccountForm.newBuilder().addAllFields(listOf(field(FieldId.ACCOUNT_NAME), field(FieldId.TRADE_CURRENCIES, Component.SELECT_ONE), field(FieldId.ADDRESS))).build(), emptyMap())
            .with(FieldId.ADDRESS, " 0x1234 ")
        val ether = crypto.with(FieldId.TRADE_CURRENCIES, "ETH").toInstantCrypto("Crypto (instant)")
        assertEquals(listOf("Crypto (instant) ETH 0x1234", "ETH", "0x1234", true), listOf(ether.accountName, ether.currencyCode, ether.address, ether.tradeInstant))
        assertEquals("Crypto (instant) USDT-ERC20 0x1234", crypto.with(FieldId.TRADE_CURRENCIES, "USDT-ERC20").toInstantCrypto("Crypto (instant)").accountName)
        assertEquals("Mine", crypto.with(FieldId.TRADE_CURRENCIES, "ETH").with(FieldId.ACCOUNT_NAME, "Mine").toInstantCrypto("Crypto (instant)").accountName)
    }

    @Test fun `a typed name stays`() = assertEquals("Mine", form.with(FieldId.ACCOUNT_NAME, "Mine").named("Revolut").value(FieldId.ACCOUNT_NAME))
}
