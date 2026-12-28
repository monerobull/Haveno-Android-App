package haveno.mobile.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.app.R
import haveno.mobile.app.session.HALTED
import haveno.mobile.app.session.Link
import haveno.mobile.core.money.Fiat
import haveno.mobile.core.network.Update
import haveno.mobile.core.offer.OfferMath
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Side
import haveno.proto.grpc.OfferInfo
import kotlin.math.abs
import protobuf.PaymentAccount

private enum class Book { Buy, Sell, Mine }

/** Whether [account] could be used to take [offer]. The daemon has the last word. */
fun fits(account: PaymentAccount, offer: OfferInfo): Boolean =
    account.paymentMethod.id == offer.paymentMethodId && account.tradeCurrenciesList.any { it.code == offer.counterCurrencyCode }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OffersScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val session = graph.session
    val offers by session.offers.state.collectAsStateWithLifecycle()
    val mine by session.myOffers.state.collectAsStateWithLifecycle()
    val prices by session.prices.state.collectAsStateWithLifecycle()
    val accounts by session.accounts.state.collectAsStateWithLifecycle()
    val ledger by session.ledgerState.collectAsStateWithLifecycle()
    val alert by session.alert.state.collectAsStateWithLifecycle()
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    val update by graph.updates.state.collectAsStateWithLifecycle()
    val halted by session.tradingHalted.collectAsStateWithLifecycle()
    val connected = connected()
    val link by session.link.collectAsStateWithLifecycle()
    // the node answers long before it has received the offers, so an empty list means nothing yet
    val ready = link == Link.Ready
    var book by rememberSaveable { mutableStateOf(Book.Buy) }
    var method by rememberSaveable { mutableStateOf<String?>(null) }
    var onlyFitting by rememberSaveable { mutableStateOf(false) }
    var noDeposit by rememberSaveable { mutableStateOf(false) }
    var picking by remember { mutableStateOf<String?>(null) }
    val currency = prefs.currency.ifEmpty { null }

    // buying XMR means taking an offer from someone who sells
    val side = offers.value.orEmpty().filter { it.direction == if (book == Book.Buy) "SELL" else "BUY" }
    // only a buyer who takes an offer can go without a deposit, so there are none of these to sell to
    val onlyNoDeposit = noDeposit && book == Book.Buy
    val wanted = if (onlyNoDeposit) side.filter(OfferMath::hasNoBuyerDeposit) else side
    val shown = wanted
        .filter { currency == null || it.counterCurrencyCode == currency }
        .filter { method == null || it.paymentMethodId == method }
        .filter { offer -> !onlyFitting || accounts.value.orEmpty().any { fits(it, offer) } }
        .sortedWith(
            if (currency != null) compareBy { (it.price.toDoubleOrNull() ?: 0.0) * if (book == Book.Buy) 1 else -1 }
            // prices in different currencies only compare by their distance from the market
            else compareBy { (OfferMath.fromMarket(it, prices.value?.get(it.counterCurrencyCode)) ?: 9.0) * if (book == Book.Buy) 1 else -1 },
        )

    Page(
        tr("Offers"),
        actions = { IconAction(R.drawable.ic_trending_up_outline, tr("Market prices")) { nav.navigate("market") } },
        floating = {
            ExtendedFloatingActionButton(
                { nav.navigate(if (book == Book.Sell) "make?side=SELL" else "make?side=BUY") },
                containerColor = palette.accent, contentColor = palette.onAccent,
            ) { Glyph(R.drawable.ic_add, null, tint = palette.onAccent); Text(tr("Create offer"), Modifier.padding(start = 8.dp)) }
        },
    ) { inner ->
        val feed = if (book == Book.Mine) mine else offers
        PullToRefreshBox(false, { session.offers.refresh(); session.myOffers.refresh() }, Modifier.padding(inner)) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                alert.value?.takeIf { it.message.isNotBlank() && !it.isUpdateInfo && it.signatureAsBase64 != prefs.messageRead }?.let { message ->
                    item { Notice(message.message, Mood.Warn, tr("Message from the Haveno network"), tr("Understood")) { graph.settings.update { copy(messageRead = message.signatureAsBase64) } } }
                }
                (update.found as? Update.Ready)?.let { new -> item { Notice(tr("Your node runs {0}.", graph.network.release), Mood.Accent, tr("Haveno {0} is available", new.version), tr("Show")) { nav.navigate("update") } } }
                if (halted) item { Notice(HALTED, Mood.Bad, tr("Trading is stopped")) }
                if (ledger.lostOffers.isNotEmpty()) item {
                    Notice(lostOffersText(ledger.lostOffers.values), Mood.Warn, lostOffersTitle(ledger.lostOffers.size), tr("Understood")) {
                        session.operations.start("lost-offers", "") { session.ledger()?.dismissLostOffers() }
                    }
                }
                item {
                    val active = mine.value.orEmpty().size
                    Choice(listOf(Book.Buy to tr("Buy XMR"), Book.Sell to tr("Sell XMR"), Book.Mine to if (active > 0) tr("Mine ({0})", active) else tr("Mine")), book) { book = it }
                }
                if (book == Book.Mine) {
                    item { Freshness(mine, connected, tr("Your offers")) }
                    items(mine.value.orEmpty().sortedByDescending { it.date }, { it.id }) { MyOfferRow(it, prices.value?.get(it.counterCurrencyCode)) { nav.navigate("offer/${it.id}") } }
                    if (mine.value?.isEmpty() == true) item { if (!ready) Empty(tr("Your offers will appear here"), tr("Your node is still starting.")) else Empty(tr("You have no offers"), tr("Create one with your own price and wait for someone to take it. It stays open while your node is online.")) }
                } else {
                    item {
                        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                            Chip(currency ?: tr("Any currency"), currency != null, arrow = true) { picking = "currency" }
                            Chip(method?.let { methodName(it) } ?: tr("Any payment"), method != null, arrow = true) { picking = "method" }
                            if (book == Book.Buy) Chip(tr("No deposit"), noDeposit) { noDeposit = !noDeposit }
                            if (!accounts.value.isNullOrEmpty()) Chip(tr("I can take"), onlyFitting) { onlyFitting = !onlyFitting }
                        }
                    }
                    item { Freshness(offers, connected, tr("Offers")) }
                    items(shown, { it.id }) { OfferRow(it, prices.value?.get(it.counterCurrencyCode)) { nav.navigate("offer/${it.id}") } }
                    if (offers.value != null && shown.isEmpty()) item {
                        val filtered = currency != null || method != null || onlyFitting || onlyNoDeposit
                        if (filtered && side.isNotEmpty()) Empty(tr("No matching offers"), if (side.size == 1) tr("1 offer does not match your filters.") else tr("{0} offers do not match your filters.", side.size), tr("Clear filters")) {
                            method = null; onlyFitting = false; noDeposit = false; graph.settings.update { copy(currency = "") }
                        } else if (!ready) Empty(tr("Offers will appear here"), tr("Your node is still collecting them."))
                        else if (halted) Empty(tr("No offers"), tr("They come back when trading is allowed again."))
                        else if (offers.value.isNullOrEmpty()) Empty(tr("No offers at all"), tr("If this stays so, the network may have stopped trading for this version. Look for an update of the app."))
                        else Empty(tr("No offers right now"), tr("Create your own and let others come to you."))
                    }
                }
            }
        }
    }
    when (picking) {
        "currency" -> {
            val counts = wanted.groupingBy { it.counterCurrencyCode }.eachCount()
            val codes = (counts.keys + listOfNotNull(currency)).sortedByDescending { counts[it] ?: 0 }
            Picker(tr("Currency"), listOf(Option<String?>(null, tr("Any currency"))) + codes.map { Option(it, it, tr("{0} offers", counts[it] ?: 0)) }, currency, { picking = null }) { picked ->
                graph.settings.update { copy(currency = picked.orEmpty()) }
            }
        }
        "method" -> {
            val counts = wanted.filter { currency == null || it.counterCurrencyCode == currency }.groupingBy { it.paymentMethodId }.eachCount()
            Picker(tr("Payment method"), listOf(Option<String?>(null, tr("Any payment"))) + (counts.keys + listOfNotNull(method)).sortedByDescending { counts[it] ?: 0 }.map { Option(it, methodName(it), tr("{0} offers", counts[it] ?: 0)) }, method, { picking = null }) { method = it }
        }
    }
}

/** "2.1% above market", colored by whether that is good for someone on [side]. */
@Composable
fun MarketDistance(offer: OfferInfo, market: Double?, side: Side) {
    val distance = OfferMath.fromMarket(offer, market) ?: return
    val good = if (side == Side.Buyer) distance <= 0 else distance >= 0
    val text = when {
        abs(distance) < 0.0005 -> tr("at market")
        distance > 0 -> tr("{0} above market", percent(distance))
        else -> tr("{0} below market", percent(-distance))
    }
    Text(text, style = MaterialTheme.typography.bodySmall.figures(), color = if (abs(distance) >= 0.1 && !good) palette.bad else if (good) palette.good else palette.soft)
}

@Composable
private fun OfferRow(offer: OfferInfo, market: Double?, onClick: () -> Unit) = Panel(padding = 14.dp, onClick = onClick) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(Fiat.price(offer.price) + " " + offer.counterCurrencyCode, style = MaterialTheme.typography.titleMedium.figures())
            MarketDistance(offer, market, OfferMath.takerSide(offer))
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(offer.method(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (offer.city.isNotBlank()) Small(offer.city)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Small(offer.amountText(), Modifier.weight(1f))
        Small(offer.volumeText())
    }
    val tags = buildList {
        if (OfferMath.hasNoBuyerDeposit(offer)) add(tr("No deposit") to Mood.Good)
        if (offer.isPrivateOffer) add(tr("Needs passphrase") to Mood.Warn)
        if (offer.requireSignedTaker) add(tr("Verified takers only") to Mood.Warn)
        signedText(offer)?.let { add(it) }
    }
    if (tags.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) { tags.forEach { Tag(it.first, it.second) } }
}

fun signedText(offer: OfferInfo): Pair<String, Mood>? = when (offer.accountSignState) {
    "ARBITRATOR", "PEER_SIGNER", "PEER_LIMIT_LIFTED" -> tr("Verified account") to Mood.Good
    "PEER_INITIAL" -> tr("Recently verified") to Mood.Plain
    "BANNED" -> tr("Banned account") to Mood.Bad
    else -> null
}

fun offerState(offer: OfferInfo): Pair<String, Mood> = when (offer.state) {
    "AVAILABLE" -> tr("Online") to Mood.Good
    "PENDING" -> tr("Preparing") to Mood.Warn
    "DEACTIVATED" -> tr("Paused") to Mood.Plain
    "RESERVED" -> tr("Being taken") to Mood.Accent
    else -> offer.state.lowercase().replaceFirstChar { it.uppercase() } to Mood.Plain
}

@Composable
private fun MyOfferRow(offer: OfferInfo, market: Double?, onClick: () -> Unit) = Panel(padding = 14.dp, onClick = onClick) {
    val buying = offer.direction == "BUY"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(trading(buying, offer.amountText()), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.figures())
        val (text, mood) = offerState(offer); Tag(text, mood)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Small(tr("{0} {1} by {2}", Fiat.price(offer.price), offer.counterCurrencyCode, offer.method()))
            MarketDistance(offer, market, if (buying) Side.Buyer else Side.Seller)
        }
        Glyph(R.drawable.ic_chevron_forward, null, tint = palette.soft, size = 16.dp)
    }
}
