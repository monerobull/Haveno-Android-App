package haveno.mobile.core.money

import org.junit.Assert.*
import org.junit.Test

class MoneroRequestTest {
    private val address = "44AFFq5kSiGBoZ4NMDwYtN18obc8AemS33DBLWs3H7otXft3XjrpDtQGv7SqSsaBYBb98uNbr2VBBEt7f2wfn3RVGQBEP3A"

    @Test fun `reads addresses and links`() {
        for (text in listOf(address, " $address\n", "monero:$address", "MONERO:$address", "monero://$address", "monero:$address?tx_description=rent"))
            assertEquals(text, MoneroRequest(address, null), MoneroRequest.parse(text))
        assertEquals(MoneroRequest(address, Xmr.parse("1.5")), MoneroRequest.parse("monero:$address?recipient_name=Bob&tx_amount=1.5"))
    }

    @Test fun `an unusable amount is left out`() {
        for (amount in listOf("", "0", "-1", "abc", "%zz", "1e99")) assertEquals(amount, MoneroRequest(address, null), MoneroRequest.parse("monero:$address?tx_amount=$amount"))
    }

    @Test fun `anything else is not a Monero address`() {
        for (text in listOf("", "bitcoin:bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", "https://example.org/$address", address.dropLast(1), address + "1", address.replace('4', '0')))
            assertNull(text, MoneroRequest.parse(text))
    }
}
