package haveno.mobile.core.money

import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class PriceHistoryTest {
    private val day = 86_400_000L
    private fun deal(day: Int, hour: Int, price: Double) = Deal(day * this.day + hour * 3_600_000L, price, 10, "SEPA")
    private fun of(vararg deals: Deal) = PriceHistory.of(deals.toList(), ZoneOffset.UTC)

    @Test fun `one odd trade does not move the line or the scale`() {
        val history = of(deal(1, 1, 100.0), deal(1, 2, 101.0), deal(1, 3, 900.0), deal(3, 1, 104.0), deal(3, 23, 106.0))!!
        assertEquals(listOf(101.0, 105.0), history.days.map { it.price })
        assertEquals(listOf(3, 2), history.days.map { it.trades })
        assertEquals(20L, history.days[1].amount)
        assertEquals(100.0, history.low, 1e-9)
        assertEquals(115.5, history.high, 1e-9)
    }

    @Test fun `days stay inside the time of their trades and in order`() {
        val history = of(deal(9, 5, 1.0), deal(2, 4, 1.0), deal(2, 8, 1.0))!!
        assertEquals(listOf(2 * day + 6 * 3_600_000L, 9 * day + 5 * 3_600_000L), history.days.map { it.at })
    }

    @Test fun `nothing is hidden when prices are close`() {
        val history = of(deal(1, 1, 100.0), deal(2, 1, 102.0))!!
        assertEquals(100.0 to 102.0, history.low to history.high)
        assertNull(of())
    }
}
