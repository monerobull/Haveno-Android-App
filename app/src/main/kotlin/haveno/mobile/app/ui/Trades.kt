package haveno.mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.app.R
import haveno.mobile.app.session.friendly
import haveno.mobile.core.money.Fiat
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Bucket
import haveno.mobile.core.trade.ChatKind
import haveno.mobile.core.trade.DisputePhase
import haveno.mobile.core.trade.LedgerState
import haveno.mobile.core.trade.Side
import haveno.mobile.core.trade.Tone
import haveno.mobile.core.trade.TradeRecord

private enum class Shelf { Current, History, Failed }

val Tone.mood get() = when (this) { Tone.Neutral -> Mood.Plain; Tone.Action -> Mood.Accent; Tone.Good -> Mood.Good; Tone.Warning -> Mood.Warn; Tone.Problem -> Mood.Bad }

@Composable
fun TradesScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val state by graph.session.ledgerState.collectAsStateWithLifecycle()
    val connected = connected()
    var shelf by rememberSaveable { mutableStateOf(Shelf.Current) }
    val all = state.trades.values.sortedByDescending { it.info.date }
    val missing = all.filter { it.missingSince != null && !it.neverStarted && it.bucket != Bucket.Closed }
    val current = all.filter { it.bucket == Bucket.Open && it.missingSince == null }
    // a finished trade the node forgot is still a finished trade; its page says that this is a saved copy
    val history = all.filter { it.bucket == Bucket.Closed && !it.neverStarted }
    val failed = all.filter { it.bucket == Bucket.Failed && it.missingSince == null || it.neverStarted }
    // money may be stuck in these, so they are never only behind a tab
    val failedWithFunds = failed.filter { it.info.isDepositsPublished && !it.info.isPayoutPublished }

    Page(tr("Trades"), actions = { IconAction(R.drawable.ic_refresh, tr("Refresh")) { graph.session.refreshAll() } }) { inner ->
        LazyColumn(Modifier.padding(inner).fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                fun label(text: String, n: Int) = if (n > 0) "$text ($n)" else text
                Choice(listOf(Shelf.Current to label(tr("Current"), current.size + missing.size), Shelf.History to label(tr("History"), history.size), Shelf.Failed to label(tr("Failed"), failed.size)), shelf) { shelf = it }
            }
            item { SyncNote(state, connected) }
            when (shelf) {
                Shelf.Current -> {
                    val waiting = current.filter { state.needsMe(it.id) }
                    section(tr("Waiting for you"), waiting) { TradeRow(it, state) { nav.navigate("trade/${it.id}") } }
                    if (state.orphanDisputes.isNotEmpty()) {
                        item { Heading(tr("Disputes without a trade")) }
                        items(state.orphanDisputes, { "dispute-" + it.tradeId }) { dispute ->
                            Panel(onClick = { nav.navigate("chat/${dispute.tradeId}/${ChatKind.Arbitrator}") }) {
                                Text(tr("Trade {0}", dispute.tradeId.substringBefore('-')), style = MaterialTheme.typography.titleMedium)
                                Body(tr("Your node reports this dispute but not the trade it belongs to. You can still talk to the arbitrator."), color = palette.soft)
                            }
                        }
                    }
                    section(tr("Failed with funds inside"), failedWithFunds) { TradeRow(it, state) { nav.navigate("trade/${it.id}") } }
                    if (missing.isNotEmpty()) item {
                        Heading(tr("No longer reported by your node"))
                        Small(tr("This is what the app saved. If you moved to another node or restored an older backup, the trades are still on the old one."))
                    }
                    items(missing, { it.id }) { TradeRow(it, state) { nav.navigate("trade/${it.id}") } }
                    section(tr("With the arbitrator"), current.filter { it !in waiting && it.view.dispute != DisputePhase.None && !it.view.finished }) { TradeRow(it, state) { nav.navigate("trade/${it.id}") } }
                    section(tr("Going on"), current.filter { it !in waiting && it.view.dispute == DisputePhase.None && !it.view.finished }) { TradeRow(it, state) { nav.navigate("trade/${it.id}") } }
                    section(tr("Done"), current.filter { it !in waiting && it.view.finished }) { TradeRow(it, state) { nav.navigate("trade/${it.id}") } }
                    if (state.complete && current.isEmpty() && missing.isEmpty() && failedWithFunds.isEmpty() && state.orphanDisputes.isEmpty())
                        item { Empty(tr("No current trades"), tr("Take an offer or create your own. Trades show up here from the first second."), tr("See offers")) { nav.navigate("offers") { popUpTo("offers") } } }
                }
                Shelf.History -> {
                    items(history, { it.id }) { TradeRow(it, state) { nav.navigate("trade/${it.id}") } }
                    if (state.complete && history.isEmpty()) item { Empty(tr("No finished trades yet"), tr("Trades move here when you close them after the payout.")) }
                }
                Shelf.Failed -> {
                    items(failed, { it.id }) { TradeRow(it, state) { nav.navigate("trade/${it.id}") } }
                    if (state.complete && failed.isEmpty()) item { Empty(tr("No failed trades"), tr("That is good. If a trade cannot be opened, you find it here.")) }
                }
            }
        }
    }
}

private fun LazyListScope.section(title: String, trades: List<TradeRecord>, row: @Composable (TradeRecord) -> Unit) {
    if (trades.isEmpty()) return
    item(key = title) { Heading(title) }
    items(trades, { it.id }) { row(it) }
}

/** An honest line about how current the list is, so an old or partial list is never taken for the truth. */
@Composable
private fun SyncNote(state: LedgerState, connected: Boolean) {
    val error = state.firstError
    when {
        !connected && state.trades.isEmpty() && !state.complete -> Notice(tr("Your trades appear here as soon as Haveno is connected."))
        !connected -> Notice(tr("Not connected. Last updated {0}.", state.trades.values.maxOfOrNull { it.seenAt }?.let(::ago) ?: tr("earlier")), Mood.Warn)
        error != null && error.kind == haveno.mobile.core.client.DaemonError.Kind.NotReady -> Notice(
            if (state.trades.isEmpty()) tr("Your trades appear here once the wallet has started.") else tr("The wallet is still starting. Last updated {0}.", ago(state.trades.values.maxOf { it.seenAt })))
        error != null -> Notice(tr("Some of this could not be updated: {0}", error.friendly()), Mood.Warn)
        !state.complete -> Notice(tr("Reading your trades…"))
    }
}

@Composable
private fun TradeRow(record: TradeRecord, state: LedgerState, onClick: () -> Unit) {
    val info = record.info
    val view = record.view
    val unread = state.unread(record.id)
    val amount = haveno.mobile.core.money.Xmr.format(info.amount) + " XMR"
    Panel(padding = 14.dp, onClick = onClick) {
        Row(Modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(view.headline, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = if (view.tone == Tone.Neutral) palette.ink else view.tone.mood.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (unread > 0) Tag(if (unread == 1) tr("1 message") else tr("{0} messages", unread), Mood.Accent)
        }
        Text("${Fiat.format(info.tradeVolume)} ${info.offer.counterCurrencyCode}".let { money -> if (view.side == Side.Buyer) tr("Buying {0} for {1}", amount, money) else tr("Selling {0} for {1}", amount, money) }, style = MaterialTheme.typography.bodyMedium.figures())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Small("${info.offer.method()} · ${dateTime(info.date)}") }
            view.deadline?.let { deadline ->
                val late = deadline < System.currentTimeMillis()
                Small(remaining(deadline).let { if (late) tr("Time is over") else it }, color = if (late || deadline - System.currentTimeMillis() < 6 * 3_600_000) palette.warn else palette.soft)
            }
        }
    }
}
