package haveno.mobile.core

import haveno.mobile.core.account.PayloadFields
import haveno.mobile.core.money.Fiat
import haveno.mobile.core.money.Xmr
import haveno.mobile.core.offer.OfferMath
import org.junit.Assert.*
import org.junit.Test
import protobuf.*

class MoneyAndOfferTest {
    @Test fun `amounts are exact`() {
        assertEquals("1.0000", Xmr.format(1_000_000_000_000))
        assertEquals("0.000000000001", Xmr.format(1))
        assertEquals("9223372.036854775807", Xmr.format(Long.MAX_VALUE))
        assertEquals("0.9999", Xmr.short(999_999_999_999))
        assertEquals("<0.0001", Xmr.short(5))
    }

    @Test fun `typed amounts`() {
        assertEquals(1_500_000_000_000, Xmr.parse("1,5"))
        assertEquals(1L, Xmr.parse("0.000000000001"))
        for (bad in listOf("", "-1", "1e5", "1.0000000000001", "1,000.5", "abc", "99999999999", " . ")) assertNull(bad, Xmr.parse(bad))
    }

    @Test fun `prices keep meaningful digits`() {
        assertEquals("0.00312345", Fiat.price("0.00312345"))
        assertEquals("345.12", Fiat.price("345.1234"))
        assertEquals("52,341", Fiat.price("52341.4"))
    }

    @Test fun `funds needed to take`() {
        val sell = offer("SELL").toBuilder().setTakerFeePct(0.0075).build()
        val f = OfferMath.toTake(sell, 2 * Xmr.ATOMIC)
        assertEquals(0L, f.tradeAmount); assertEquals(300_000_000_000, f.deposit); assertEquals(15_000_000_000, f.fee)
        val small = OfferMath.toTake(sell.toBuilder().setDirection("BUY").build(), Xmr.ATOMIC / 10)
        assertEquals("minimum deposit", OfferMath.MIN_DEPOSIT, small.deposit)
        assertEquals(Xmr.ATOMIC / 10, small.tradeAmount)
        assertEquals(0L, OfferMath.toTake(sell.toBuilder().setBuyerSecurityDepositPct(0.0).build(), Xmr.ATOMIC).total)
    }

    @Test fun `margin sign follows the maker's side`() {
        val o = offer("BUY").toBuilder().setUseMarketBasedPrice(true).setMarketPriceMarginPct(0.05).build()
        assertEquals(-0.05, OfferMath.fromMarket(o, null)!!, 1e-9)
        assertEquals(0.05, OfferMath.fromMarket(o.toBuilder().setDirection("SELL").build(), null)!!, 1e-9)
        assertEquals(0.1, OfferMath.fromMarket(offer().toBuilder().setPrice("110").build(), 100.0)!!, 1e-9)
    }

    @Test fun `nested account details are all listed`() {
        val sepa = PaymentAccountPayload.newBuilder().setId("x").setPaymentMethodId("SEPA").setCountryBasedPaymentAccountPayload(
            CountryBasedPaymentAccountPayload.newBuilder().setCountryCode("DE").addAcceptedCountryCodes("FR")
                .setSepaAccountPayload(SepaAccountPayload.newBuilder().setHolderName("Ann Example").setIban("DE00").setBic("X")),
        ).build()
        val fields = PayloadFields.of(sepa).associate { it.label to it.value }
        assertEquals("Ann Example", fields["Account holder"]); assertEquals("DE00", fields["IBAN"])
        assertFalse(fields.keys.any { "accepted" in it.lowercase() })
    }
}
