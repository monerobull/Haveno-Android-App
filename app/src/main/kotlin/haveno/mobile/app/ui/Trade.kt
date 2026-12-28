package haveno.mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.app.R
import haveno.mobile.app.session.Op
import haveno.mobile.core.account.PayloadFields
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.HavenoClient
import haveno.mobile.core.money.Fiat
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Bucket
import haveno.mobile.core.trade.ChatKind
import haveno.mobile.core.trade.DisputePhase
import haveno.mobile.core.trade.Need
import haveno.mobile.core.trade.Side
import haveno.mobile.core.trade.Step
import haveno.mobile.core.trade.TradeRecord
import haveno.mobile.core.trade.TradeView
import haveno.proto.grpc.TradeInfo
import protobuf.PaymentAccountPayload

/** How the other trader wants to be paid, or where their payment comes from. Null until the daemon reveals it. */
fun peerAccount(info: TradeInfo): PaymentAccountPayload? = info.contract.run {
    if (info.offer.isMyOffer) takerPaymentAccountPayload.takeIf { hasTakerPaymentAccountPayload() } else makerPaymentAccountPayload.takeIf { hasMakerPaymentAccountPayload() }
}

private fun myAccount(info: TradeInfo): PaymentAccountPayload? = info.contract.run {
    if (info.offer.isMyOffer) makerPaymentAccountPayload.takeIf { hasMakerPaymentAccountPayload() } else takerPaymentAccountPayload.takeIf { hasTakerPaymentAccountPayload() }
}

@Composable
fun TradeScreen(id: String) {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val state by session.ledgerState.collectAsStateWithLifecycle()
    val record = state.trades[id]
    if (record == null) {
        ScrollPage(tr("Trade"), { nav.popBackStack() }) {
            if (state.complete) Empty(tr("Trade not found"), tr("Your node does not know this trade.")) else Empty(tr("Loading"), tr("Your trades are being read."))
        }
        return
    }
    val info = record.info
    val view = record.view
    val connected = connected()
    val key = "trade/$id"
    val op = operation(key)
    val busy = op is Op.Running
    var dialog by remember { mutableStateOf<String?>(null) }
    var problems by rememberSaveable { mutableStateOf(false) }
    var closing by rememberSaveable { mutableStateOf(false) }
    val money = "${Fiat.format(info.tradeVolume)} ${info.offer.counterCurrencyCode}"
    val peer = peerAccount(info)
    val peerName = peer?.let { payload ->
        val fields = PayloadFields.of(payload)
        (fields.firstOrNull { it.name.lowercase() == "holder_name" } ?: fields.firstOrNull { field -> listOf("name", "mail", "address").any { it in field.name.lowercase() } })?.value?.take(60)
    }

    fun run(label: String, block: suspend HavenoClient.() -> Unit) = session.operations.start(key, label) {
        val client = session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "Not connected")
        client.block()
        // so the page never shows the old state with an active button; if this read fails, the regular one catches up
        try { session.ledger()?.put(client.trade(id)) } catch (t: Throwable) { DaemonError.from(t) }
    }
    val scroll = rememberScrollState()
    // the result is told at the top of the page
    LaunchedEffect(op) {
        // a trade that was moved to history is done with
        if (op == Op.Done && closing) { session.operations.clear(key); nav.popBackStack() }
        else if (op is Op.Done || op is Op.Failed) { closing = false; scroll.animateScrollTo(0) }
    }

    /** Reads the trade once more right before the step that cannot be undone. */
    suspend fun HavenoClient.recheck(expected: Need) {
        val fresh = trade(id)
        session.ledger()?.put(fresh)
        if (TradeView.of(fresh, record.bucket).action != expected) throw DaemonError(DaemonError.Kind.Rejected, tr("The trade has changed meanwhile. Look at its state again."))
    }

    ScrollPage(trading(view.side == Side.Buyer, xmr(info.amount)), { nav.popBackStack() }, scroll = scroll, bottom = mainAction(view, record, connected, busy, op) { need ->
        when (need) {
            Need.SendPayment -> dialog = "sent"
            Need.ConfirmReceipt -> dialog = "received"
            Need.ResendPaymentSent -> run(tr("Sending again")) { confirmPaymentSent(id) }
            Need.ResendReceipt -> run(tr("Sending again")) { confirmPaymentReceived(id) }
            Need.AnswerCancel -> dialog = "agree"
            Need.FinishCancel -> run(tr("Cancelling the trade")) { recheck(Need.FinishCancel); finishCancel(id) }
            Need.Close -> { closing = true; run(tr("Closing")) { completeTrade(id) } }
            Need.Nothing -> {}
        }
    }) {
        if (record.missingSince != null) Notice(
            if (record.neverStarted) tr("This trade ended before any money was locked, and your node removed it.")
            else tr("Your node stopped listing this trade {0}. Below is what was last known. If money was locked in it, keep your backups and ask for help with the trade ID.", ago(record.missingSince!!)),
            if (record.neverStarted) Mood.Plain else Mood.Bad, tr("No longer reported by your node"), tr("Remove from the app")) { dialog = "dismiss" }
        else if (!connected) Notice(tr("Not connected. Last updated {0}.", ago(record.seenAt)), Mood.Warn)
        OpNotice(op) { session.operations.clear(key) }

        Panel(color = if (view.tone.mood == Mood.Plain) palette.surface else view.tone.mood.wash) {
            Text(view.headline, style = MaterialTheme.typography.headlineMedium, color = if (view.tone.mood == Mood.Plain) palette.ink else view.tone.mood.ink)
            Body(view.explanation)
            view.deadline?.let {
                val late = it < System.currentTimeMillis()
                Small(if (late) tr("The time for this trade is over. If the other side does not react, open a dispute.") else tr("Finish by {0} · {1}", dateTime(it), remaining(it)), color = if (late) palette.bad else palette.soft)
            }
        }
        Steps(view)

        if (view.side == Side.Buyer && view.need in setOf(Need.SendPayment, Need.Nothing) && view.step == Step.Payment && view.dispute == DisputePhase.None && info.hasValidDepositAmounts) {
            Panel {
                Text(tr("Payment details"), style = MaterialTheme.typography.titleMedium)
                Small(tr("Tap a line to copy it."))
                Fact(tr("Amount"), money, copy = true, strong = true)
                Fact(tr("Method"), info.offer.method())
                if (peer == null) Body(if (connected) tr("Loading the account details…") else tr("Connect to see the account details."), color = palette.soft)
                else PayloadFields.of(peer).forEach { Fact(it.label, it.value, copy = true) }
            }
            Notice(tr("Pay from your own account and send the exact amount. Never write Monero, XMR or Haveno in the payment reference, because banks may freeze such payments."), Mood.Warn)
        }

        Heading(tr("Chat"))
        Group {
            if (view.dispute != DisputePhase.None || state.disputes[id] != null) {
                ChatLink(tr("Arbitrator"), state.unread(id, ChatKind.Arbitrator), state.messages(id, ChatKind.Arbitrator).lastOrNull()?.message) { nav.navigate("chat/$id/${ChatKind.Arbitrator}") }
                Line()
            }
            ChatLink(tr("Trading peer"), state.unread(id, ChatKind.Trader), state.messages(id, ChatKind.Trader).lastOrNull()?.message) { nav.navigate("chat/$id/${ChatKind.Trader}") }
        }

        Panel {
            Text(tr("Details"), style = MaterialTheme.typography.titleMedium)
            Fact(if (view.side == Side.Buyer) tr("You pay") else tr("You get"), money)
            Fact(tr("Price"), "${Fiat.price(info.price)} ${info.offer.counterCurrencyCode}")
            Fact(tr("Payment"), info.offer.method())
            // the daemon reports the deposit after the network fee that was taken from it
            val (deposit, networkFee) = if (view.side == Side.Buyer) info.buyerSecurityDeposit to info.buyerDepositTxFee else info.sellerSecurityDeposit to info.sellerDepositTxFee
            Fact(tr("Your deposit"), xmr(deposit + networkFee))
            if (networkFee > 0) Fact(tr("Network fee, from the deposit"), xmr(networkFee))
            Fact(tr("Your fee"), xmr(if (view.isMaker) info.makerFee else info.takerFee))
            Fact(tr("Started"), dateTime(info.date))
            Fact(tr("Trade ID"), id, copy = true, mono = true)
            listOf(tr("Your deposit transaction") to (if (view.isMaker) info.makerDepositTxId else info.takerDepositTxId), tr("Peer's deposit transaction") to (if (view.isMaker) info.takerDepositTxId else info.makerDepositTxId), tr("Payout transaction") to info.payoutTxId)
                .filter { it.second.isNotBlank() }.forEach { (label, hash) -> Fact(label, hash.take(8) + "…" + hash.takeLast(6), mono = true) }
        }
        if (peer != null && !(view.side == Side.Buyer && view.step == Step.Payment && view.dispute == DisputePhase.None)) Panel {
            Text(tr("The other trader's account"), style = MaterialTheme.typography.titleMedium)
            PayloadFields.of(peer).forEach { Fact(it.label, it.value, copy = true) }
        }
        myAccount(info)?.let { mine -> Panel { Text(tr("Your account in this trade"), style = MaterialTheme.typography.titleMedium); PayloadFields.of(mine).forEach { Fact(it.label, it.value) } } }

        if (view.canRequestCancel || view.canOpenDispute) {
            TextButton({ problems = !problems }) { Text(if (problems) tr("Hide") else tr("Problem with this trade?")) }
            if (problems) Group {
                LinkRow(R.drawable.ic_chatbubble_ellipses_outline, tr("Write to the other trader"), tr("Solves most problems")) { nav.navigate("chat/$id/${ChatKind.Trader}") }
                if (view.canRequestCancel) { Line(); LinkRow(R.drawable.ic_close, tr("Ask to cancel"), tr("Both sides get everything back if the other agrees")) { if (connected && !busy) dialog = "cancel" } }
                if (view.canOpenDispute) { Line(); LinkRow(R.drawable.ic_alert_circle_outline, tr("Open a dispute"), tr("An arbitrator decides who gets the funds"), mood = Mood.Bad) { if (connected && !busy) dialog = "dispute" } }
            }
        }
    }

    when (dialog) {
        "sent" -> Confirm(tr("Did you send the money?"), tr("This tells the seller to look for your payment. Only confirm once you really sent it; a false confirmation can cost you your deposit."),
            tr("Yes, it is sent"), { dialog = null }, check = if (peerName != null) tr("I sent {0} to {1} by {2}", money, peerName, info.offer.method()) else tr("I sent {0} by {1}", money, info.offer.method())) {
            run(tr("Telling the seller")) { recheck(Need.SendPayment); confirmPaymentSent(id) }
        }
        "received" -> Confirm(tr("Release {0}?", xmr(info.amount)), tr("This cannot be undone. Verify that you have received the payment. Do not rely on messages, emails or screenshots.") +
            (if (view.dispute != DisputePhase.None) tr("\n\nThis also ends the dispute: the buyer gets the XMR.") else ""),
            tr("Release"), { dialog = null }, check = if (peerName != null) tr("{0} from {1} arrived in my account", money, peerName) else tr("{0} arrived in my account", money)) {
            run(tr("Releasing the XMR")) { recheck(Need.ConfirmReceipt); confirmPaymentReceived(id) }
        }
        "agree" -> Confirm(tr("Agree to cancel?"), if (view.side == Side.Buyer) tr("The trade ends and both deposits are returned. Only agree if you have not sent any money.") else tr("The trade ends and both sides get their funds back."),
            tr("Agree"), { dialog = null }, check = if (view.side == Side.Buyer) tr("I have not sent any money") else null) { run(tr("Cancelling the trade")) { recheck(Need.AnswerCancel); agreeToCancel(id, view.side) } }
        "cancel" -> Confirm(tr("Ask to cancel?"), if (view.side == Side.Buyer) tr("The other trader gets your request and can agree or decline. Until then the trade goes on. Do not send the payment after asking.") else tr("The other trader gets your request and can agree or decline. Until then the trade goes on."),
            tr("Ask"), { dialog = null }) { run(tr("Asking to cancel")) { requestCancel(id) } }
        "dispute" -> Confirm(tr("Open a dispute?"), tr("An arbitrator takes over, asks both sides for proof and decides who gets the funds. This can take days and cannot be taken back. Try writing to the other trader first."),
            tr("Open dispute"), { dialog = null }, danger = true) { run(tr("Opening the dispute")) { openDispute(id) } }
        "dismiss" -> Confirm(tr("Remove from the app?"), tr("Only this app's copy is removed. The trade comes back if your node reports it again."), tr("Remove"), { dialog = null }, danger = true) {
            nav.popBackStack(); session.operations.start("dismiss/$id", "") { session.ledger()?.dismissMissing(id) }
        }
    }
}

private fun mainAction(view: TradeView, record: TradeRecord, connected: Boolean, busy: Boolean, op: Op?, onAction: (Need) -> Unit): (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? {
    if (busy) return { MainButton((op as Op.Running).label + "…", busy = true) {} }
    if (record.missingSince != null) return null
    val label = when (view.action) {
        Need.Nothing -> return null
        Need.SendPayment -> tr("I sent the payment")
        Need.ConfirmReceipt -> tr("The money arrived")
        Need.ResendPaymentSent, Need.ResendReceipt -> tr("Try again now")
        Need.AnswerCancel -> tr("Agree to cancel")
        Need.FinishCancel -> tr("Finish cancelling")
        Need.Close -> tr("Move to history")
    }
    return {
        MainButton(label, enabled = connected) { onAction(view.action) }
        if (view.need == Need.AnswerCancel) DeclineButton(record.id, connected)
    }
}

@Composable
private fun DeclineButton(id: String, connected: Boolean) {
    val session = LocalGraph.current.session
    SideButton(tr("Decline and go on"), Modifier.fillMaxWidth(), enabled = connected, mood = Mood.Plain) {
        session.operations.start("trade/$id", tr("Declining")) { (session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "")).declineCancel(id) }
    }
}

@Composable
private fun ChatLink(title: String, unread: Int, last: String?, onClick: () -> Unit) =
    LinkRow(R.drawable.ic_chatbubble_ellipses_outline, title, last?.lineSequence()?.firstOrNull()?.take(80)?.ifBlank { null } ?: tr("No messages yet"), badge = if (unread > 0) tr("{0} new", unread) else null, onClick = onClick)

@Composable
private fun Steps(view: TradeView) {
    val names = listOf(tr("Open"), tr("Confirm"), tr("Pay"), tr("Check"), tr("Payout"))
    val now = view.step.ordinal
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = tr("Step {0} of 5: {1}", now + 1, names[now]) }, Arrangement.spacedBy(6.dp)) {
        Step.entries.forEach { step ->
            val done = step.ordinal < now || view.finished
            Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) {
                Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(when { done -> palette.good; step.ordinal == now -> if (view.tone.mood == Mood.Plain) palette.accent else view.tone.mood.ink; else -> palette.line }))
                Text(names[step.ordinal], Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = if (step.ordinal == now && !view.finished) palette.ink else palette.soft, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
    }
}
