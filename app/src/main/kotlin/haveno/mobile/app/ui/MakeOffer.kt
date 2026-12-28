package haveno.mobile.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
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
import haveno.mobile.core.offer.OfferMath
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Side
import haveno.proto.grpc.EditOfferRequest
import haveno.proto.grpc.PostOfferRequest
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.roundToInt

/** Creates an offer, changes one ([edit]), or starts from a copy that shares its funds ([clone]). */
@Composable
fun MakeOfferScreen(clone: String?, edit: String?, startSide: String?) {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val accounts by session.accounts.state.collectAsStateWithLifecycle()
    val prices by session.prices.state.collectAsStateWithLifecycle()
    val balances by session.balances.state.collectAsStateWithLifecycle()
    val mine by session.myOffers.state.collectAsStateWithLifecycle()
    val source = (clone ?: edit)?.let { id -> mine.value?.firstOrNull { it.id == id } }

    var direction by rememberSaveable { mutableStateOf(startSide ?: "BUY") }
    var accountId by rememberSaveable { mutableStateOf<String?>(null) }
    var currency by rememberSaveable { mutableStateOf<String?>(null) }
    var amountText by rememberSaveable { mutableStateOf("") }
    var minText by rememberSaveable { mutableStateOf("") }
    var follow by rememberSaveable { mutableStateOf(true) }
    var distanceText by rememberSaveable { mutableStateOf("0") }
    var fixedText by rememberSaveable { mutableStateOf("") }
    var trigger by rememberSaveable { mutableStateOf("") }
    // in whole percent
    var deposit by rememberSaveable { mutableIntStateOf(15) }
    var terms by rememberSaveable { mutableStateOf("") }
    var private by rememberSaveable { mutableStateOf(false) }
    var noDeposit by rememberSaveable { mutableStateOf(false) }
    var exact by rememberSaveable { mutableStateOf(true) }
    var more by rememberSaveable { mutableStateOf(false) }
    var filled by rememberSaveable { mutableStateOf(false) }
    var picking by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf(false) }

    LaunchedEffect(source) {
        val s = source ?: return@LaunchedEffect
        if (filled) return@LaunchedEffect
        filled = true
        direction = s.direction; accountId = s.paymentAccountId; currency = s.counterCurrencyCode
        amountText = Xmr.toDecimal(s.amount).stripTrailingZeros().toPlainString()
        minText = if (OfferMath.isRange(s)) Xmr.toDecimal(s.minAmount).stripTrailingZeros().toPlainString() else ""
        follow = s.useMarketBasedPrice
        distanceText = BigDecimal(OfferMath.fromMargin(s.direction, s.marketPriceMarginPct) * 100).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        fixedText = s.price; trigger = s.triggerPrice.takeIf { it != "0" }.orEmpty()
        deposit = ((if (s.direction == "BUY") s.buyerSecurityDepositPct else s.sellerSecurityDepositPct) * 100).roundToInt().coerceIn(15, 50)
        terms = s.extraInfo; private = s.isPrivateOffer
    }

    // with a single account there is nothing to choose; a copy is usually meant for another one
    LaunchedEffect(accounts.value) { if (edit == null && clone == null && accountId == null) accountId = accounts.value?.singleOrNull()?.id }

    val side = if (direction == "BUY") Side.Buyer else Side.Seller
    val selling = side == Side.Seller
    val account = accounts.value.orEmpty().firstOrNull { it.id == accountId }
    val codes = account?.tradeCurrenciesList?.map { it.code }.orEmpty()
    // an edited offer keeps its account and currency
    val code = if (edit != null) currency else currency?.takeIf { it in codes } ?: codes.singleOrNull()
    val crypto = code != null && Fiat.isCrypto(code)
    val market = code?.let { prices.value?.get(it) }
    val distance = distanceText.trim().removeSuffix("%").replace(',', '.').toDoubleOrNull()?.div(100)
    val price: BigDecimal? = when {
        !follow -> Xmr.decimal(fixedText)?.takeIf { it.signum() > 0 }
        market != null && distance != null -> BigDecimal(market * (1 + distance)).setScale(if (crypto) 8 else 4, RoundingMode.HALF_UP)
        else -> null
    }
    val actualDistance = if (follow) distance else if (market != null && price != null) price.toDouble() / market - 1 else null
    val amount = Xmr.parse(amountText)
    val min = if (minText.isBlank()) amount else Xmr.parse(minText)
    // there is a highest amount too, but only the daemon knows it: the limit that comes with a payment method is not the one that counts
    val amountError = when {
        amountText.isBlank() -> null
        amount == null -> tr("Not a valid amount")
        amount < OfferMath.MIN_TRADE_AMOUNT -> tr("At least {0}", xmr(OfferMath.MIN_TRADE_AMOUNT))
        else -> null
    }
    val minError = when {
        minText.isBlank() -> null
        min == null -> tr("Not a valid amount")
        min < OfferMath.MIN_TRADE_AMOUNT -> tr("At least {0}", xmr(OfferMath.MIN_TRADE_AMOUNT))
        amount != null && min > amount -> tr("Not more than the full amount")
        else -> null
    }
    val privateNoDeposit = selling && private && noDeposit
    val funds = amount?.let {
        val (maker, _, makerForBoth) = if (crypto) LocalGraph.current.network.crypto else LocalGraph.current.network.traditional
        OfferMath.toMake(side, it, deposit / 100.0, if (privateNoDeposit) makerForBoth else maker)
    }
    // an offer can wait for money that is still locked, like the change of the last one
    val usable = balances.value?.let { maxOf(it.availableBalance, it.unscheduledBalance) }
    val short = clone == null && edit == null && funds != null && (usable ?: Long.MAX_VALUE) < funds.total
    // then the offer waits for that first, and sets its own funds aside only afterwards
    val waits = !short && funds != null && (balances.value?.availableBalance ?: Long.MAX_VALUE) < funds.total
    val key = "make/${edit ?: clone ?: "new"}"
    val op = operation(key)
    val busy = op is Op.Running
    var passphrase by rememberSaveable { mutableStateOf<String?>(null) }
    OnDone(key) {
        passphrase = session.newPassphrase.value
        session.newPassphrase.value = null
        if (passphrase == null) nav.popBackStack("offers", false)
    }
    passphrase?.let { Published(it) { nav.popBackStack("offers", false) }; return }

    fun submit() = session.operations.start(key, tr("Saving")) {
        val client = session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "")
        // the market may have moved since the margin was typed; the daemon applies it to its own price
        if (edit != null) client.editOffer(EditOfferRequest.newBuilder().setOfferId(edit).setCurrencyCode(code!!)
            .setUseMarketBasedPrice(follow).setMarketPriceMarginPct(if (follow) OfferMath.toMargin(direction, distance!!) else 0.0)
            .setPrice(if (follow) "" else price!!.toPlainString()).setTriggerPrice(if (follow) trigger.trim() else "").setExtraInfo(terms.trim()).build())
        else session.newPassphrase.value = client.postOffer(PostOfferRequest.newBuilder().setDirection(direction).setCurrencyCode(code!!).setPaymentAccountId(account!!.id)
            .setAmount(amount!!).setMinAmount(min!!)
            .setUseMarketBasedPrice(follow).setMarketPriceMarginPct(if (follow) OfferMath.toMargin(direction, distance!!) else 0.0)
            .setPrice(if (follow) "" else price!!.toPlainString()).setTriggerPrice(if (follow) trigger.trim() else "")
            .setSecurityDepositPct(deposit / 100.0).setReserveExactAmount(exact)
            .setExtraInfo(terms.trim()).setIsPrivateOffer(private).setBuyerAsTakerWithoutDeposit(privateNoDeposit).setSourceOfferId(clone.orEmpty()).build()).challenge.takeIf { it.isNotBlank() }
    }

    val ready = connected() && code != null && price != null && terms.length <= OfferMath.MAX_EXTRA_INFO &&
        (edit != null || amount != null && min != null && amountError == null && minError == null && !short)
    val bad = actualDistance != null && (if (selling) -actualDistance else actualDistance) > 0.1

    ScrollPage(if (edit != null) tr("Change offer") else if (clone != null) tr("Copy offer") else tr("Create offer"), { nav.popBackStack() }, bottom = {
        // the node counts the change of the last offer only once it is in a block
        val soon = short && balances.value!!.let { it.availableBalance + it.pendingBalance >= funds!!.total }
        if (short) Small(if (soon) tr("Your XMR is still locked, for example by your last offer. Try again in a few minutes. It takes longer if other offers are waiting too.")
            else tr("You need {0} available, but have {1}.", xmr(funds!!.total), xmr(usable ?: 0)), color = palette.warn)
        if (follow && code != null && prices.value != null && market == null) Small(tr("There is no market price for {0} right now. Use a fixed price.", code), color = palette.warn)
        MainButton(if (busy) (if (edit != null) tr("Saving…") else tr("Publishing…")) else if (edit != null) tr("Save changes") else tr("Review offer"), enabled = ready, busy = busy) { confirming = true }
    }) {
        OpNotice(op) { session.operations.clear(key) }
        if (edit == null && clone == null) Choice(listOf("BUY" to tr("Buy XMR"), "SELL" to tr("Sell XMR")), direction) {
            // what is good for a buyer is bad for a seller, so a chosen difference must not carry over
            if (it != direction) { direction = it; distanceText = "0" }
        }

        if (edit == null) {
            Heading(if (selling) tr("Get paid to") else tr("Pay from"))
            if (accounts.value?.isEmpty() == true) Notice(if (selling) tr("Add the bank account or app you want to be paid to. Traders only see it once a trade starts.") else tr("Add the bank account or app you want to pay with. Traders only see it once a trade starts."), Mood.Accent, action = tr("Add payment account")) { nav.navigate("newaccount") }
            else Group {
                LinkRow(R.drawable.ic_card_outline, account?.accountName ?: tr("Choose an account"), account?.let { methodName(it.paymentMethod.id) }) { picking = "account" }
                if (codes.size > 1) { Line(); LinkRow(R.drawable.ic_swap_vertical, code ?: tr("Choose a currency"), tr("Currency")) { picking = "currency" } }
            }
            Heading(tr("Amount"))
            Panel {
                Entry(amountText, { amountText = it }, tr("Amount"), suffix = "XMR", error = amountError, keyboard = KeyboardType.Decimal,
                    hint = if (amount != null && price != null) tr("about {0} {1}", Fiat.format(OfferMath.volume(amount, price, crypto).stripTrailingZeros().toPlainString()), code) else null)
                Entry(minText, { minText = it }, tr("Smallest part someone may take (optional)"), suffix = "XMR", error = minError, keyboard = KeyboardType.Decimal, hint = tr("Offers with a range are taken more often."))
            }
        }

        Heading(tr("Price"))
        Panel {
            Choice(listOf(true to tr("Follow market"), false to tr("Fixed")), follow) { follow = it }
            if (follow) {
                Entry(distanceText, { distanceText = it }, tr("Difference from market"), suffix = "%", keyboard = KeyboardType.Text,
                    error = if (distance == null) tr("Enter a number, for example 2 or -1.5") else null,
                    hint = if (selling) tr("Higher means more for you, lower gets it taken faster.") else tr("Lower means cheaper for you, higher gets it taken faster."))
                val above = listOf("1", "3", "5"); val below = listOf("-1", "-3", "-5")
                Presets(tr("More for you"), listOf("0") + if (selling) above else below, distanceText) { distanceText = it }
                Presets(tr("Taken faster"), if (selling) below else above, distanceText) { distanceText = it }
            } else Entry(fixedText, { fixedText = it }, tr("Price for 1 XMR"), suffix = code, keyboard = KeyboardType.Decimal)
            if (price != null) Fact(tr("Your price now"), "${Fiat.price(price)} $code", strong = true)
            if (market != null) Fact(tr("Market"), "${Fiat.price(BigDecimal(market))} $code") else if (code != null && prices.value != null) Small(tr("No market price is known for {0}. Use a fixed price.", code), color = palette.warn)
            if (bad) Notice(tr("This is {0} worse for you than the market.", percent(abs(actualDistance!!))), Mood.Warn)
        }

        if (edit == null) Panel {
            Fact(tr("Your deposit"), "$deposit%", strong = true)
            Slider(deposit.toFloat(), { deposit = it.roundToInt() }, Modifier.semantics { contentDescription = tr("Deposit") }, valueRange = 15f..50f, colors = SliderDefaults.colors(inactiveTrackColor = palette.raised), enabled = clone == null)
            Small(tr("Both sides lock this much. You get it back when the trade is done. More makes it costlier to misbehave, but fewer people can take your offer."))
        }

        TextButton({ more = !more }) { Text(if (more) tr("Fewer options") else tr("More options")) }
        if (more) Panel {
            Entry(terms, { terms = it }, tr("Your terms (optional)"), lines = 3, hint = tr("{0} of {1}. Everyone can read this.", terms.length, OfferMath.MAX_EXTRA_INFO), error = if (terms.length > OfferMath.MAX_EXTRA_INFO) tr("Too long") else null)
            if (follow) Entry(trigger, { trigger = it }, if (selling) tr("Pause if the market price goes below (optional)") else tr("Pause if the market price goes above (optional)"), suffix = code, keyboard = KeyboardType.Decimal)
            if (edit == null) {
                Toggle(tr("Private offer"), tr("Only people with a passphrase can take it. You get the passphrase after creating it."), private) { private = it }
                if (selling && private) Toggle(tr("Buyer needs no deposit"), tr("For people who have no XMR yet. You pay both fees and carry more risk."), noDeposit) { noDeposit = it }
            }
        }

        if (edit == null && funds != null && funds.total > 0) Panel {
            if (selling) Fact(tr("Amount for sale"), xmr(funds.tradeAmount))
            Fact(tr("Deposit, returned after"), xmr(funds.deposit)); Fact(tr("Fee, only if taken"), xmr(funds.fee)); Line()
            Fact(tr("Needed from your wallet"), xmr(funds.total), strong = true, valueColor = if (short) palette.bad else palette.ink)
            if (clone == null) { Line(); Toggle(tr("Reserve only what is needed"), tr("Costs a mining fee, and about 20 minutes pass until the offer is online. Without it, more of your XMR may be locked while the offer is open."), exact) { exact = it } }
            if (clone != null) Small(tr("Shared with the offer you copied. When one is taken, the other is withdrawn."))
        }
    }
    when (picking) {
        "account" -> Picker(tr("Your account"), accounts.value.orEmpty().map { Option(it.id, it.accountName, methodName(it.paymentMethod.id) + ", " + it.tradeCurrenciesList.joinToString(" ") { c -> c.code }.take(60)) } + Option("+", tr("Add another account")), accountId, { picking = null }) {
            if (it == "+") nav.navigate("newaccount") else accountId = it
        }
        "currency" -> Picker(tr("Currency"), codes.map { Option(it, it) }, code, { picking = null }) { currency = it }
    }
    if (confirming) Confirm(
        if (edit != null) tr("Save changes?") else (if (selling) tr("Sell {0}", xmr(amount ?: 0)) else tr("Buy {0}", xmr(amount ?: 0))) + tr("?"),
        "${price?.let { Fiat.price(it) }} $code".let { now -> if (follow) tr("The price follows the market ({0}), now {1}.", percent(distance ?: 0.0, true), now) else tr("The price is fixed at {0}.", now) } +
            (if (edit == null) "\n\n" + (if (private) tr("Only someone with the passphrase can take this offer. You get the passphrase after publishing.") else tr("Anyone can take this offer while your node is online.")) +
                (when {
                    clone != null -> ""
                    exact && waits -> tr("\n\nYour XMR is still locked, for example by your last offer. Your node waits until it is free and then sets aside exactly what is needed. The offer goes online by itself after that, which can take an hour or longer.")
                    exact -> tr("\n\nYour node first sets aside exactly what is needed. The offer goes online by itself after that, in about 20 minutes.")
                    waits -> tr("\n\nYour XMR is still locked, for example by your last offer. The offer goes online by itself once it is free, in about 20 minutes.")
                    else -> ""
                }) +
                (if (privateNoDeposit) tr("\n\nThe buyer pays no deposit and no fee. You pay both fees, and a buyer who never pays loses nothing. Only give the passphrase to someone you trust.") else "") +
                (if (selling) tr("\n\nWhen it is taken you are bound to the trade, so be ready to check for the payment within the trade period.") else tr("\n\nWhen it is taken you are bound to the trade, so be ready to pay within the trade period.")) else "") +
            (if (bad) tr("\n\nAttention: this price is {0} worse for you than the market.", percent(abs(actualDistance!!))) else ""),
        if (edit != null) tr("Save") else tr("Publish"), { confirming = false },
    ) { submit() }
}

/** A private offer is useless until somebody gets its passphrase, so that comes right after publishing. */
@Composable
private fun Published(passphrase: String, onDone: () -> Unit) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    BackHandler(onBack = onDone)
    ScrollPage(tr("Offer published"), onDone, bottom = { MainButton(tr("Done"), onClick = onDone) }) {
        Panel {
            Text(tr("Passphrase"), style = MaterialTheme.typography.titleMedium)
            SelectionContainer { Text(passphrase, style = MaterialTheme.typography.headlineSmall) }
            SideButton(if (copied) tr("Copied") else tr("Copy"), Modifier.fillMaxWidth()) { copyText(context, tr("Passphrase"), passphrase); copied = true }
        }
        Body(tr("These words are needed to take your offer. Send them privately to the person you want to trade with."))
        Body(tr("You can find them again on the offer's page, under Offers → Mine."), color = palette.soft)
    }
}

@Composable
private fun Presets(label: String, values: List<String>, chosen: String, onPick: (String) -> Unit) =
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Small(label, Modifier.weight(1f))
        values.forEach { Chip((if (it.toInt() > 0) "+" else "") + it.replace('-', '−') + "%", chosen == it, onPanel = true) { onPick(it) } }
    }

@Composable
fun Toggle(title: String, detail: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    Row(
        Modifier.toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.bodyLarge); Small(detail) }
        Switch(on, null, enabled = enabled)
    }
