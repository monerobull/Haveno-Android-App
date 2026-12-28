package haveno.mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.app.R
import haveno.mobile.app.session.Op
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.money.Fiat
import haveno.mobile.core.money.Xmr
import haveno.mobile.core.offer.Funds
import haveno.mobile.core.offer.OfferMath
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Side
import haveno.proto.grpc.OfferInfo
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
fun OfferScreen(id: String) {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val offers by session.offers.state.collectAsStateWithLifecycle()
    val mine by session.myOffers.state.collectAsStateWithLifecycle()
    val my = mine.value?.firstOrNull { it.id == id }
    val live = offers.value?.firstOrNull { it.id == id }
    // what the user is looking at must not change or vanish by itself; a change is shown and has to be accepted
    var seen by remember { mutableStateOf<OfferInfo?>(null) }
    LaunchedEffect(live) { if (seen == null) seen = live }

    OnDone("withdraw/$id") { nav.popBackStack("offers", false) }
    val withdrawn = operation("withdraw/$id") != null

    val offer = seen
    val ledger by session.ledgerState.collectAsStateWithLifecycle()
    when {
        // a trade has the ID of its offer
        my == null && !withdrawn && offer == null && id in ledger.trades -> ScrollPage(tr("Offer"), { nav.popBackStack() }) {
            Empty(tr("This offer was taken"), tr("It is a trade now."), tr("Open the trade")) { nav.navigate("trade/$id") { popUpTo("offers") } }
        }
        my != null -> MyOffer(my)
        offer != null -> TakeOffer(offer, gone = offers.value != null && live == null, changed = live != null && live.offerPayloadHash != offer.offerPayloadHash) { seen = live }
        else -> ScrollPage(tr("Offer"), { nav.popBackStack() }) {
            if (offers.value == null || mine.value == null) Freshness(offers, connected(), tr("Offer")) else if (!withdrawn) Empty(tr("This offer is gone"), tr("It was taken or withdrawn."))
        }
    }
}

@Composable
private fun TakeOffer(offer: OfferInfo, gone: Boolean, changed: Boolean, onAcceptChange: () -> Unit) {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val accounts by session.accounts.state.collectAsStateWithLifecycle()
    val prices by session.prices.state.collectAsStateWithLifecycle()
    val balances by session.balances.state.collectAsStateWithLifecycle()
    val side = OfferMath.takerSide(offer)
    val buying = side == Side.Buyer
    val crypto = Fiat.isCrypto(offer.counterCurrencyCode)
    val price = offer.price.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val range = OfferMath.isRange(offer)

    var amountText by rememberSaveable(offer.id) { mutableStateOf(Xmr.toDecimal(offer.amount).stripTrailingZeros().toPlainString()) }
    val amount = Xmr.parse(amountText)
    val amountError = when {
        amount == null -> tr("Enter an amount")
        amount < offer.minAmount -> tr("At least {0}", xmr(offer.minAmount))
        amount > offer.amount -> tr("At most {0}", xmr(offer.amount))
        else -> null
    }
    val fitting = accounts.value.orEmpty().filter { fits(it, offer) }
    var accountId by rememberSaveable { mutableStateOf<String?>(null) }
    val account = fitting.firstOrNull { it.id == accountId } ?: fitting.singleOrNull()
    var picking by remember { mutableStateOf(false) }
    var passphrase by rememberSaveable { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }

    val key = "take/${offer.id}"
    val op = operation(key)
    val busy = op is Op.Running
    OnDone(key) { nav.popBackStack("offers", false); nav.navigate("trade/${offer.id}") }

    val volume = amount?.let { OfferMath.volume(it, price, crypto) }
    val volumeText = volume?.let { Fiat.format(it.stripTrailingZeros().toPlainString()) + " " + offer.counterCurrencyCode } ?: "–"
    val funds = amount?.let { OfferMath.toTake(offer, it) } ?: Funds(0, 0, 0)
    val short = balances.value?.let { it.availableBalance < funds.total } ?: false
    fun verb(amount: String) = if (buying) tr("Buy {0}", amount) else tr("Sell {0}", amount)
    val verb = if (buying) tr("Buy") else tr("Sell")

    fun take() = session.operations.start(key, tr("Opening the trade")) {
        val client = session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "Not connected")
        val trade = client.takeOffer(offer, account!!.id, amount!!, passphrase)
        session.ledger()?.put(trade)
    }

    ScrollPage(if (buying) tr("Buy Monero") else tr("Sell Monero"), { nav.popBackStack() }, bottom = {
        val problem = when {
            busy -> tr("This takes a minute or two. You can leave this screen.")
            gone -> tr("This offer is no longer available.")
            changed -> tr("The trader changed this offer.")
            accounts.value != null && fitting.isEmpty() -> null
            short -> tr("You need {0} available, but have {1}.", xmr(funds.total), xmr(balances.value?.availableBalance ?: 0))
            else -> null
        }
        problem?.let { Small(it, color = palette.warn) }
        MainButton(
            if (busy) tr("Opening the trade…") else if (amountError == null) verb(xmr(amount!!)) else verb,
            enabled = connected() && !gone && !changed && amountError == null && account != null && !short && (!offer.isPrivateOffer || passphrase.isNotBlank()), busy = busy,
        ) { confirming = true }
    }) {
        OpNotice(op) { session.operations.clear(key) }
        if (busy) Notice(tr("Both sides and an arbitrator are setting up a shared wallet over Tor. This takes a minute or two. You can leave this screen."), Mood.Accent)
        if (changed) Notice(tr("The price or terms are different now. Look at them again before you go on."), Mood.Warn, tr("Offer changed"), tr("Show new terms"), onAcceptChange)

        Panel {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(Fiat.price(offer.price) + " " + offer.counterCurrencyCode, Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium.figures())
            }
            MarketDistance(offer, prices.value?.get(offer.counterCurrencyCode), side)
            Line()
            Fact(tr("Payment"), offer.method())
            if (offer.city.isNotBlank()) Fact(tr("City"), offer.city)
            if (offer.acceptedCountriesString.isNotBlank()) Fact(tr("Countries"), offer.acceptedCountriesString)
            if (offer.accountAgeWitnessDate > 0) Fact(tr("Trader's account"), tr("since {0}", dates().format(java.util.Date(offer.accountAgeWitnessDate))))
            signedText(offer)?.let { Fact(tr("Trust"), it.first, valueColor = it.second.ink) }
        }
        if (offer.extraInfo.isNotBlank()) Panel { Text(tr("Terms from the trader"), style = MaterialTheme.typography.titleMedium); Body(offer.extraInfo) }

        if (range) Panel {
            Entry(amountText, { amountText = it }, tr("Amount"), suffix = "XMR", error = amountError, hint = tr("{0} to {1}", Xmr.plain(offer.minAmount), Xmr.plain(offer.amount)), keyboard = KeyboardType.Decimal, enabled = !busy)
            Slider(
                (amount ?: offer.minAmount).coerceIn(offer.minAmount, offer.amount).toFloat(),
                { amountText = Xmr.toDecimal(it.toLong().coerceIn(offer.minAmount, offer.amount)).setScale(4, RoundingMode.DOWN).max(Xmr.toDecimal(offer.minAmount)).stripTrailingZeros().toPlainString() },
                Modifier.semantics { contentDescription = tr("Amount") }, enabled = !busy, valueRange = offer.minAmount.toFloat()..offer.amount.toFloat(),
                colors = SliderDefaults.colors(inactiveTrackColor = palette.raised),
            )
        }

        Panel {
            Fact(if (buying) tr("You pay") else tr("You get"), volumeText, strong = true)
            Fact(if (buying) tr("You get") else tr("You pay"), amount?.let(::xmr) ?: "–", strong = true)
            Line()
            if (funds.total == 0L) Body(tr("You need no XMR for this trade."), color = palette.good)
            else {
                if (!buying) Fact(tr("Locked for the trade"), xmr(funds.tradeAmount))
                Fact(tr("Deposit, returned after"), xmr(funds.deposit))
                Fact(tr("Fee"), xmr(funds.fee))
                Fact(tr("Needed from your wallet"), xmr(funds.total), valueColor = if (short) palette.bad else palette.ink)
                Small(tr("The Monero network fee is taken from the deposit, so a little less comes back."))
            }
        }

        if (offer.isPrivateOffer) Entry(passphrase, { passphrase = it }, tr("Passphrase"), hint = tr("The trader gives it to you."))

        Heading(if (buying) tr("Pay from") else tr("Get paid to"))
        when {
            accounts.value == null -> Freshness(accounts, connected(), tr("Accounts"))
            fitting.isEmpty() -> Notice(tr("This offer needs a {0} account for {1}. The other trader only sees it once the trade starts.", offer.method(), offer.counterCurrencyCode), Mood.Accent, tr("Add your account first"), tr("Add {0} account", offer.method())) {
                nav.navigate("newaccount?method=${offer.paymentMethodId}&currency=${offer.counterCurrencyCode}")
            }
            else -> Group { LinkRow(R.drawable.ic_card_outline, account?.accountName ?: tr("Choose an account"), account?.let { offer.method() }) { if (!busy) picking = true } }
        }
    }
    if (picking) Picker(tr("Your account"), fitting.map { Option(it.id, it.accountName) }, account?.id, { picking = false }) { accountId = it }
    if (confirming) Confirm(
        verb(xmr(amount ?: 0)) + tr("?"),
        (if (buying) tr("You will have to send {0} by {1} once the deposits are confirmed, about 20 minutes from now.", volumeText, offer.method()) else tr("The buyer will send you {0} by {1}.", volumeText, offer.method())) +
            (if (funds.total > 0) tr("\n\nIf you do not follow the trade rules, you can lose up to {0} of the trade amount.", percent(offer.penaltyFeePct)) else ""),
        verb, { confirming = false },
    ) { take() }
}

@Composable
private fun MyOffer(offer: OfferInfo) {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val prices by session.prices.state.collectAsStateWithLifecycle()
    val buying = offer.direction == "BUY"
    val key = "offer/${offer.id}"
    val op = operation(key)
    val busy = op is Op.Running || operation("withdraw/${offer.id}") is Op.Running
    var deleting by remember { mutableStateOf(false) }
    val connected = connected()
    val withdrawal = operation("withdraw/${offer.id}")
    fun run(label: String, key: String = "offer/${offer.id}", block: suspend haveno.mobile.core.client.HavenoClient.() -> Unit) =
        session.operations.start(key, label) { (session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "")).block() }

    ScrollPage(tr("Your offer"), { nav.popBackStack() }) {
        if (op is Op.Failed) OpNotice(op) { session.operations.clear(key) }
        if (withdrawal is Op.Failed) OpNotice(withdrawal) { session.operations.clear("withdraw/${offer.id}") }
        Panel {
            val (text, mood) = offerState(offer); Tag(((op as? Op.Running) ?: (withdrawal as? Op.Running))?.label ?: text, mood)
            Text(trading(buying, offer.amountText()), style = MaterialTheme.typography.titleLarge.figures())
            when (offer.state) {
                "PENDING" -> Body(if (offer.splitOutputTxHash.isBlank()) tr("Waiting until your XMR is free. It is still locked, for example by your last offer. The offer goes online by itself after that, which can take an hour or longer.")
                    else tr("Your funds are being set aside. The offer goes online by itself once they are confirmed, in about 20 minutes."), color = palette.soft)
                "DEACTIVATED" -> Body(if (offer.triggerPrice.isNotBlank() && offer.triggerPrice != "0") tr("Paused, possibly because the market reached your limit. Nobody can take it.") else tr("Nobody can see or take it until you resume it."), color = palette.soft)
                "AVAILABLE" -> Body(tr("Others can take it while your node is online."), color = palette.soft)
            }
        }
        if (offer.challenge.isNotBlank()) Panel {
            Text(tr("Passphrase"), style = MaterialTheme.typography.titleMedium)
            Body(tr("Only someone with this passphrase can take the offer. Send it to them privately."), color = palette.soft)
            Fact(tr("Passphrase"), offer.challenge, copy = true)
        }
        Panel {
            Fact(tr("Price"), "${Fiat.price(offer.price)} ${offer.counterCurrencyCode}", strong = true)
            prices.value?.get(offer.counterCurrencyCode)?.takeIf { !offer.useMarketBasedPrice }?.let { MarketDistance(offer, it, if (buying) Side.Buyer else Side.Seller) }
            Fact(tr("Compared to market"), if (offer.useMarketBasedPrice) tr("follows, {0}", percent(OfferMath.fromMargin(offer.direction, offer.marketPriceMarginPct), true)) else tr("fixed price"))
            Fact(if (buying) tr("You pay") else tr("You get"), offer.volumeText())
            Fact(tr("Payment"), offer.method())
            if (offer.triggerPrice.isNotBlank() && offer.triggerPrice != "0") Fact(tr("Pauses at"), "${offer.triggerPrice} ${offer.counterCurrencyCode}")
            Fact(tr("Your deposit"), percent(if (buying) offer.buyerSecurityDepositPct else offer.sellerSecurityDepositPct))
            Fact(tr("Created"), dateTime(offer.date))
            Fact(tr("Offer ID"), offer.id.substringBefore('-'), copy = true)
        }
        if (offer.extraInfo.isNotBlank()) Panel { Text(tr("Your terms"), style = MaterialTheme.typography.titleMedium); Body(offer.extraInfo) }
        Group {
            if (offer.state == "DEACTIVATED") { LinkRow(R.drawable.ic_play_outline, tr("Resume"), tr("Put it back online")) { if (connected && !busy) run(tr("Resuming")) { setOfferActive(offer.id, true) } }; Line() }
            if (offer.state == "AVAILABLE") { LinkRow(R.drawable.ic_pause_outline, tr("Pause"), tr("Hide it without losing it")) { if (connected && !busy) run(tr("Pausing")) { setOfferActive(offer.id, false) } }; Line() }
            if (offer.state != "RESERVED") { LinkRow(R.drawable.ic_create_outline, tr("Change price or terms")) { nav.navigate("make?edit=${offer.id}") }; Line() }
            LinkRow(R.drawable.ic_copy_outline, tr("Copy to a new offer"), tr("The same funds back both, for example for another payment method")) { nav.navigate("make?clone=${offer.id}") }; Line()
            LinkRow(R.drawable.ic_trash_outline, tr("Withdraw offer"), mood = Mood.Bad) { if (connected && !busy) deleting = true }
        }
    }
    if (deleting) Confirm(tr("Withdraw this offer?"), tr("It is removed and the funds set aside for it become available again."), tr("Withdraw"), { deleting = false }, danger = true) { run(tr("Withdrawing"), "withdraw/${offer.id}") { session.ledger()?.withdrawing(offer.id) { cancelOffer(offer.id) } ?: cancelOffer(offer.id) } }
}
