package haveno.mobile.core.money

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One finished trade on the network. */
data class Deal(val date: Long, val price: Double, val amount: Long, val method: String)

/** All trades of one day. [price] is the median, which a few odd trades cannot move. [at] lies between the first and the last of them. */
data class DayPrice(val day: LocalDate, val at: Long, val price: Double, val trades: Int, val amount: Long)

/** The price line and the part of the scale worth showing. Trades outside [low] to [high] would flatten everything else. */
class PriceHistory(val deals: List<Deal>, val days: List<DayPrice>, val low: Double, val high: Double) {
    companion object {
        private const val ROOM = 0.1

        /** Null without trades. */
        fun of(deals: List<Deal>, zone: ZoneId = ZoneId.systemDefault()): PriceHistory? {
            if (deals.isEmpty()) return null
            val days = deals.groupBy { Instant.ofEpochMilli(it.date).atZone(zone).toLocalDate() }.toSortedMap().map { (day, all) ->
                DayPrice(day, all.minOf { it.date } / 2 + all.maxOf { it.date } / 2, median(all.map { it.price }), all.size, all.sumOf { it.amount })
            }
            val low = maxOf(deals.minOf { it.price }, days.minOf { it.price } * (1 - ROOM))
            val high = minOf(deals.maxOf { it.price }, days.maxOf { it.price } * (1 + ROOM))
            return PriceHistory(deals, days, low, high)
        }

        private fun median(values: List<Double>): Double = values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
    }
}
