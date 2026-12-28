package haveno.mobile.core.client

import io.grpc.Status
import org.junit.Assert.*
import org.junit.Test

class DaemonErrorTest {
    private fun halted(text: String, status: Status = Status.UNKNOWN) = DaemonError.from(status.withDescription(text).asException()).tradingHalted

    @Test fun `recognises that trading was switched off`() {
        assertTrue(halted("Error signing offer x: Arbitrator nacked SignOfferRequest for offer x: Offer version number is too low: 1.15.0 < 2.0.0"))
        assertTrue(halted("Your version of Haveno is not compatible for trading anymore. Please update to the latest Haveno version."))
        assertTrue(halted("Please update to the latest Haveno version. A mandatory update was released which disables trading for old versions."))
    }

    @Test fun `reads the highest amount out of a refusal`() {
        fun limit(text: String, status: Status = Status.UNKNOWN) = DaemonError.from(status.withDescription(text).asException()).amountLimit
        assertEquals(528_000_000_000_000, limit("Amount must be below maximum amount of 528.0 XMR"))
        assertEquals(1_500_000_000_000, limit("java.lang.IllegalArgumentException: Amount must be below maximum amount of 1.5 XMR"))
        assertEquals(3_000_000_000_000, limit("Trade amount exceeds trade limit of 3.00 XMR for payment account 0c9f-3"))
        assertNull(limit("Amount must be above minimum amount of 0.05 XMR")); assertNull(limit("Trade amount exceeds offer amount"))
        assertNull(limit("Trade amount exceeds trade limit of 1,000.00 XMR for payment account x")) // unclear, so the daemon's own words are shown
        assertNull(limit("Amount must be below maximum amount of 528.0 XMR", Status.UNAVAILABLE))
    }

    @Test fun `other refusals are something else`() {
        assertFalse(halted("Not enough funds"))
        assertFalse(halted("not compatible for trading anymore", Status.UNAVAILABLE))
    }
}
