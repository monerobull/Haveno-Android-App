package haveno.mobile.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.core.money.DayPrice
import haveno.mobile.core.money.Deal
import haveno.mobile.core.money.Fiat
import haveno.mobile.core.money.PriceHistory
import haveno.mobile.core.money.Xmr
import haveno.mobile.core.text.tr
import java.math.BigDecimal
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import protobuf.TradeStatistics3

/** Older crypto statistics count the other way round; the market price tells which reading makes sense. */
private fun deal(s: TradeStatistics3, market: Double?): Deal {
    val raw = s.price / 1e8
    val inverted = if (raw > 0) 1 / raw else 0.0
    val price = if (market != null && raw > 0 && Fiat.isCrypto(s.currency) && abs(ln(inverted / market)) < abs(ln(raw / market))) inverted else raw
    return Deal(s.date, price, s.amount, s.paymentMethod)
}

@Composable
fun MarketScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val prices by graph.session.prices.state.collectAsStateWithLifecycle()
    val statistics by graph.session.statistics.state.collectAsStateWithLifecycle()
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    var days by rememberSaveable { mutableStateOf(30) }
    val counts = remember(statistics.value) { statistics.value.orEmpty().groupingBy { it.currency }.eachCount() }
    val code = prefs.currency.ifEmpty { counts.maxByOrNull { it.value }?.key ?: "EUR" }
    val market = prices.value?.get(code)
    val since = System.currentTimeMillis() - days * 86_400_000L
    val deals = remember(statistics.value, code, days, market == null) {
        statistics.value.orEmpty().filter { it.currency == code && it.date >= since }.map { deal(it, market) }.filter { it.price > 0 }.sortedBy { it.date }
    }
    val history = remember(deals) { PriceHistory.of(deals) }
    ListPage(tr("Market prices"), { nav.popBackStack() }, actions = { Box(Modifier.padding(end = 12.dp)) { Chip(code, true, arrow = true) { picking = true } } }) {
        item { Freshness(prices, connected(), tr("Market prices")) }
        if (market != null) item {
            Panel {
                Small(tr("1 XMR is worth about"))
                Text("${Fiat.price(BigDecimal(market))} $code", style = MaterialTheme.typography.headlineMedium.figures())
            }
        }
        item { Choice(listOf(7 to tr("Week"), 30 to tr("Month"), 90 to tr("3 months"), 365 to tr("Year")), days) { days = it } }
        item { Freshness(statistics, connected(), tr("Finished trades")) }
        if (statistics.value != null) {
            if (deals.size >= 2 && history != null) item {
                Panel {
                    Text(tr("Median Price"), style = MaterialTheme.typography.titleMedium)
                    DealChart(history, code)
                    Row { Small(tr("{0} trades", deals.size), Modifier.weight(1f)); Small(tr("{0} XMR in total", Xmr.short(deals.sumOf { it.amount }))) }
                }
            } else item { Empty(tr("Too few trades to draw"), tr("Try a longer time or another currency.")) }
            if (deals.isNotEmpty()) item {
                Panel {
                    Text(tr("Latest trades"), style = MaterialTheme.typography.titleMedium)
                    deals.takeLast(25).asReversed().forEach { Fact(dateTime(it.date), "${Fiat.price(BigDecimal(it.price))} · ${Xmr.short(it.amount)} XMR") }
                }
            }
        }
    }
    if (picking) Picker(tr("Currency"), (counts.keys + prices.value.orEmpty().keys).sortedByDescending { counts[it] ?: 0 }.map { Option(it, it, tr("{0} trades", counts[it] ?: 0)) }, code, { picking = false }) {
        graph.settings.update { copy(currency = it) }
    }
}

/** 1, 2 or 5 times a power of ten, at least [raw]. */
private fun roundStep(raw: Double): Double {
    val power = 10.0.pow(floor(log10(raw)))
    return listOf(1, 2, 5, 10).first { it * power >= raw } * power
}

/** The line is each day's median price, the dots are single trades. Touch and slide to read a day. */
@Composable
private fun DealChart(history: PriceHistory, code: String) {
    val days = history.days
    var touched by remember(history) { mutableStateOf<DayPrice?>(null) }
    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelMedium.figures().copy(color = palette.soft)
    val line = palette.accent; val grid = palette.line; val surface = palette.surface; val soft = palette.soft
    val room = ((history.high - history.low) * 0.08).coerceAtLeast(history.high * 0.005)
    val bottom = history.low - room; val top = history.high + room
    // a few round prices inside the range
    val step = roundStep((top - bottom) / 4)
    val ticks = generateSequence(ceil(bottom / step) * step) { it + step }.takeWhile { it <= top }.map { measurer.measure(Fiat.price(BigDecimal(it).setScale(8, java.math.RoundingMode.HALF_UP)), label) to it }.toList()
    val gutter = (ticks.maxOfOrNull { it.first.size.width } ?: 0) + with(LocalDensity.current) { 8.dp.toPx() }
    val from = history.deals.first().date; val to = history.deals.last().date.coerceAtLeast(from + 1)
    fun x(date: Long, width: Float) = gutter + (date - from).toFloat() / (to - from) * (width - gutter)
    fun price(value: Double) = Fiat.price(BigDecimal(value))
    val format = dates()
    fun trades(n: Int) = if (n == 1) tr("1 trade") else tr("{0} trades", n)

    Small(touched?.let { "${format.format(Date(it.at))}: ${price(it.price)} $code, ${trades(it.trades)}, ${Xmr.short(it.amount)} XMR" } ?: tr("Touch the chart to see a day"))
    Canvas(
        Modifier.fillMaxWidth().height(200.dp)
            .semantics { contentDescription = tr("Typical price per day from {0} to {1}, between {2} and {3} {4}", format.format(Date(from)), format.format(Date(to)), price(days.minOf { it.price }), price(days.maxOf { it.price }), code) }
            .pointerInput(history) {
                fun pick(at: Float) { touched = days.minBy { abs(x(it.at, size.width.toFloat()) - at) } }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    pick(down.position.x)
                    horizontalDrag(down.id) { pick(it.position.x); it.consume() }
                }
            },
    ) {
        val plot = size.height - 22.dp.toPx()
        fun y(value: Double) = (plot * (1 - (value - bottom) / (top - bottom))).toFloat()
        for ((text, value) in ticks) {
            drawLine(grid, Offset(gutter, y(value)), Offset(size.width, y(value)), 1.dp.toPx())
            drawText(text, topLeft = Offset(0f, y(value) - text.size.height / 2f))
        }
        val dots = history.deals.filter { it.price in history.low..history.high }.map { Offset(x(it.date, size.width), y(it.price)) }
        // many trades fall on the same spot in a long period
        drawPoints(dots, PointMode.Points, soft.copy(alpha = if (dots.size > 1000) 0.22f else 0.45f), 3.dp.toPx(), StrokeCap.Round)
        val path = Path().apply { days.forEachIndexed { i, d -> if (i == 0) moveTo(x(d.at, size.width), y(d.price)) else lineTo(x(d.at, size.width), y(d.price)) } }
        drawPath(path, line, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        val start = measurer.measure(format.format(Date(from)), label); val end = measurer.measure(format.format(Date(to)), label)
        drawText(start, topLeft = Offset(gutter, size.height - start.size.height))
        drawText(end, topLeft = Offset(size.width - end.size.width, size.height - end.size.height))
        touched?.let {
            val at = Offset(x(it.at, size.width), y(it.price))
            drawLine(soft, Offset(at.x, 0f), Offset(at.x, plot), 1.dp.toPx())
            drawCircle(surface, 7.dp.toPx(), at); drawCircle(line, 5.dp.toPx(), at)
        }
    }
}
