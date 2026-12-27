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

    @Test fun `other refusals are something else`() {
        assertFalse(halted("Not enough funds"))
        assertFalse(halted("not compatible for trading anymore", Status.UNAVAILABLE))
    }
}
