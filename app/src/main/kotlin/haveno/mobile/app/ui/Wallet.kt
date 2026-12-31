package haveno.mobile.app.ui

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import haveno.mobile.app.MainActivity
import haveno.mobile.app.R
import haveno.mobile.app.session.Op
import haveno.mobile.app.session.friendly
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.money.MoneroRequest
import haveno.mobile.core.money.Xmr
import haveno.mobile.core.text.tr
import haveno.proto.grpc.XmrTx

private val XmrTx.net: Long get() = incomingTransfersList.sumOf { it.amount.toLongOrNull() ?: 0 } - (if (hasOutgoingTransfer()) outgoingTransfer.amount.toLongOrNull() ?: 0 else 0)

/** Haveno's own transactions mostly carry the trade in no field, so only plain facts are shown. */
private val XmrTx.status: Pair<String, Mood> get() = when {
    !isConfirmed -> tr("Not confirmed yet") to Mood.Warn
    isLocked -> tr("Confirming") to Mood.Warn
    else -> "" to Mood.Plain
}

@Composable
fun WalletScreen() {
    val graph = LocalGraph.current
    val desktop = onDesktop()
    val nav = LocalNav.current
    val balances by graph.session.balances.state.collectAsStateWithLifecycle()
    val txs by graph.session.transactions.state.collectAsStateWithLifecycle()
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    val connected = connected()
    Page(tr("Wallet")) { inner ->
        LazyColumn(Modifier.padding(inner).fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val b = balances.value
            if (b == null) item { Freshness(balances, connected, tr("Your balance")) }
            else item {
                Panel {
                    Small(tr("Available"))
                    Text(xmr(b.availableBalance), style = MaterialTheme.typography.headlineMedium.figures())
                    if (b.pendingBalance > 0) Fact(tr("Arriving, usable in about 20 minutes"), xmr(b.pendingBalance))
                    if (b.reservedOfferBalance > 0) Fact(tr("Set aside for your offers"), xmr(b.reservedOfferBalance))
                    if (b.reservedTradeBalance > 0) Fact(tr("Locked in trades"), xmr(b.reservedTradeBalance))
                    if (balances.error != null) Small(tr("Could not update: {0}", balances.error!!.friendly()), color = palette.warn)
                    Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(10.dp)) {
                        SideButton(tr("Receive"), Modifier.weight(1f)) { nav.navigate("receive") }
                        SideButton(tr("Send"), Modifier.weight(1f), enabled = b.availableBalance > 0) { nav.navigate("send") }
                    }
                }
            }
            if (connected && !prefs.seedSaved && !desktop) item {
                Notice(tr("If this phone breaks or gets lost, only your seed words and a backup file bring your money and trades back."), Mood.Warn, tr("Secure your wallet"), tr("Write down seed words")) { nav.navigate("seed") }
            }
            val list = txs.value
            if (list != null) {
                item { Heading(tr("Transactions")) }
                if (list.isEmpty()) item { Empty(tr("No transactions yet"), tr("Receive some Monero to sell it or to pay deposits.")) }
                items(list.sortedByDescending { /* seconds, unlike all other times of the daemon */ if (it.timestamp > 0) it.timestamp else Long.MAX_VALUE }, { it.hash }) { tx ->
                    Panel(padding = 14.dp, onClick = { nav.navigate("tx/${tx.hash}") }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val incoming = tx.net >= 0
                            Glyph(if (incoming) R.drawable.ic_arrow_down else R.drawable.ic_arrow_up, null, tint = if (incoming) palette.good else palette.soft, size = 20.dp)
                            Column(Modifier.weight(1f)) {
                                Text(if (incoming) tr("Received") else tr("Sent"), style = MaterialTheme.typography.bodyLarge)
                                Small(tx.status.first.ifEmpty { if (tx.timestamp > 0) dateTime(tx.timestamp * 1000) else "" }, color = tx.status.second.ink)
                            }
                            Text((if (incoming) "+" else "−") + Xmr.format(kotlin.math.abs(tx.net)), style = MaterialTheme.typography.bodyLarge.figures(), color = if (incoming) palette.good else palette.ink)
                        }
                    }
                }
            } else if (b != null) item { Freshness(txs, connected, tr("Transactions")) }
        }
    }
}

@Composable
fun TransactionScreen(hash: String) {
    val txs by LocalGraph.current.session.transactions.state.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val tx = txs.value?.firstOrNull { it.hash == hash }
    ScrollPage(tr("Transaction"), { nav.popBackStack() }) {
        if (tx == null) { Freshness(txs, connected(), tr("Transaction")); return@ScrollPage }
        Panel {
            Text((if (tx.net >= 0) "+" else "−") + xmr(kotlin.math.abs(tx.net)), style = MaterialTheme.typography.headlineMedium.figures())
            Fact(tr("Status"), tx.status.first.ifEmpty { tr("Confirmed") })
            if (tx.timestamp > 0) Fact(tr("Date"), dateTime(tx.timestamp * 1000))
            tx.fee.toLongOrNull()?.takeIf { it > 0 }?.let { Fact(tr("Network fee"), xmr(it)) }
            if (tx.height > 0) Fact(tr("Block"), "%,d".format(tx.height))
        }
        Panel {
            Fact(tr("Transaction ID"), tx.hash, copy = true, mono = true)
            if (tx.hasOutgoingTransfer()) tx.outgoingTransfer.destinationsList.forEach { Fact(tr("To"), it.address, copy = true, mono = true) }
        }
    }
}

@Composable
fun ReceiveScreen() {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val context = LocalContext.current
    val client by session.client.collectAsStateWithLifecycle()
    var address by rememberSaveable { mutableStateOf("") }
    var round by rememberSaveable { mutableStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(client, round) {
        if (address.isEmpty()) client?.let { runCatching { it.newSubaddress() }.fold({ address = it; problem = null }, { e -> problem = DaemonError.from(e).friendly() }) }
    }
    ScrollPage(tr("Receive"), { nav.popBackStack() }) {
        problem?.let { Notice(it, Mood.Bad, action = tr("Try again")) { round++ } }
        if (address.isEmpty()) { if (problem == null) Empty(tr("Getting an address"), if (client == null) tr("Haveno is still connecting.") else tr("One moment.")); return@ScrollPage }
        val code = remember(address) { qr("monero:$address") }
        Box(Modifier.fillMaxWidth(), Alignment.Center) {
            Image(code.asImageBitmap(), tr("QR code of your address"), Modifier.widthIn(max = 260.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(Color.White).padding(12.dp), filterQuality = FilterQuality.None)
        }
        Panel { SelectionContainer { Text(address, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace) } }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SideButton(tr("Copy"), Modifier.weight(1f)) { copyText(context, tr("Address"), address) }
            SideButton(tr("Share"), Modifier.weight(1f)) { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, address), null)) }
        }
        Body(tr("A new address is made each time you open this, so payments cannot be linked. Older ones keep working."), color = palette.soft)
        if (LocalGraph.current.network.test) Notice(tr("This is a test network. Do not send real Monero here; it would be lost."), Mood.Warn)
    }
}

private fun qr(text: String): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
    val pixels = IntArray(matrix.width * matrix.height) { if (matrix[it % matrix.width, it / matrix.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}

@Composable
fun SendScreen() {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val balances by session.balances.state.collectAsStateWithLifecycle()
    var address by rememberSaveable { mutableStateOf("") }
    var amountText by rememberSaveable { mutableStateOf("") }
    var all by rememberSaveable { mutableStateOf(false) }
    // signed but not sent; lost with the screen on purpose, so an old one is never sent by accident
    var ready by remember { mutableStateOf<List<XmrTx>?>(null) }
    val available = balances.value?.availableBalance ?: 0
    val target = MoneroRequest.parse(address)?.address.orEmpty()
    val amount = if (all) available else Xmr.parse(amountText)
    val addressOk = target.isNotEmpty()
    var scanning by rememberSaveable { mutableStateOf(false) }
    val amountError = when {
        all || amountText.isBlank() -> null
        amount == null || amount == 0L -> tr("Not a valid amount")
        amount > available -> tr("You have {0} available", xmr(available))
        else -> null
    }
    val prepare = operation("prepare"); val relay = operation("relay")
    var sent by rememberSaveable { mutableStateOf(false) }
    OnDone("prepare") {}
    OnDone("relay") { sent = true; ready = null }

    if (sent) {
        ScrollPage(tr("Sent"), bottom = { MainButton(tr("Done")) { nav.popBackStack("wallet", false) } }) {
            Empty(tr("On its way"), tr("Your Monero was sent. It appears in your transactions in a moment."))
        }
        return
    }
    if (scanning) {
        ScanScreen(tr("Point the camera at the QR code of a Monero address."), tr("This QR code is not a Monero address."), MoneroRequest::parse, { scanning = false }) { request ->
            address = request.address
            request.amount?.let { amountText = Xmr.plain(it); all = false }
            scanning = false
        }
        return
    }
    val txs = ready
    ScrollPage(if (txs == null) tr("Send") else tr("Check and send"), { if (txs != null) ready = null else nav.popBackStack() }, bottom = {
        if (txs == null) MainButton(tr("Review"), enabled = connected() && addressOk && amount != null && amount > 0 && amountError == null, busy = prepare is Op.Running) {
            session.operations.start("prepare", tr("Preparing")) {
                val client = session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "")
                ready = if (all) client.createSweep(target) else listOf(client.createTx(target, amount!!))
            }
        } else MainButton(tr("Send now"), busy = relay is Op.Running, enabled = connected() && relay == null) {
            session.operations.start("relay", tr("Sending")) { (session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "")).relay(txs) }
        }
    }) {
        OpNotice(prepare) { session.operations.clear("prepare") }
        OpNotice(relay) { session.operations.clear("relay"); ready = null }
        if (txs == null) {
            Entry(address, { address = it }, tr("Monero address"), lines = 3, error = if (address.isNotBlank() && !addressOk) tr("This is not a complete Monero address") else null, keyboard = KeyboardType.Password,
                trailing = { IconAction(R.drawable.ic_qr_code_outline, tr("Scan QR code"), tint = palette.accent) { scanning = true } })
            Entry(if (all) Xmr.format(available) else amountText, { amountText = it }, tr("Amount"), suffix = "XMR", keyboard = KeyboardType.Decimal, error = amountError, hint = tr("{0} available", xmr(available)), enabled = !all)
            TextButton({ all = !all }) { Text(if (all) tr("Enter an amount instead") else tr("Send everything")) }
        } else {
            val fee = txs.sumOf { it.fee.toLongOrNull() ?: 0 }
            val total = txs.sumOf { it.outgoingTransfer.amount.toLongOrNull() ?: 0 }
            Panel { Fact(tr("Amount"), xmr(total), strong = true); Fact(tr("Network fee"), xmr(fee)); Line(); Fact(tr("Total"), xmr(total + fee), strong = true) }
            Panel { Small(tr("To")); Text(target, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace) }
            Notice(tr("Compare the first and last characters with the address you were given. Sent Monero cannot be called back."), Mood.Warn)
        }
    }
}

@Composable
fun SeedScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    if (onDesktop()) {
        ScrollPage(tr("Seed words"), { nav.popBackStack() }) {
            Body(tr("Your wallet is on your computer, and its seed words are only shown there: in Haveno, under Account, Wallet seed."))
            Notice(tr("Anyone who has these words can take your money. No arbitrator, trader or developer will ever ask for them."), Mood.Warn)
        }
        return
    }
    val activity = LocalContext.current as MainActivity
    val client by graph.session.client.collectAsStateWithLifecycle()
    // never saved: turning the phone asks again
    var words by remember { mutableStateOf<List<String>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var asked by remember { mutableStateOf(!activity.canLock) }
    var shown by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(client, shown) {
        if (shown && words == null) client?.let { runCatching { it.seed() }.fold({ words = it.trim().split(Regex("\\s+")) }, { e -> problem = DaemonError.from(e).friendly() }) }
    }
    Secret()
    ScrollPage(tr("Seed words"), { nav.popBackStack() }, bottom = {
        if (words == null) MainButton(tr("Show seed words"), enabled = client != null, busy = shown && problem == null) {
            problem = null
            if (asked) shown = true else activity.authenticate(tr("Show your seed words"), { problem = it }) { asked = true; shown = true }
        } else MainButton(tr("I saved them")) {
            if (copied) forgetCopied(activity, SEED_LABEL)
            graph.settings.update { copy(seedSaved = true) }; nav.popBackStack()
        }
    }) {
        problem?.let { Notice(it, Mood.Bad) }
        val list = words
        if (list == null) {
            Body(tr("These 25 words are your wallet. Write them on paper or save them in a password manager, where nobody else finds them."))
            Notice(tr("Anyone who has these words can take your money. No arbitrator, trader or developer will ever ask for them."), Mood.Warn)
            Body(tr("The words bring back your money, but not open trades and payment accounts. For those, also save a backup file."), color = palette.soft)
            TextButton({ nav.navigate("backup") }) { Text(tr("Go to backup")) }
        } else {
            Panel {
            list.chunked(2).forEachIndexed { row, pair ->
                Row { pair.forEachIndexed { i, word -> Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                    Text("${row * 2 + i + 1}".padStart(2), style = MaterialTheme.typography.bodyLarge.figures(), color = palette.soft)
                    Text(word, style = MaterialTheme.typography.bodyLarge)
                } }; if (pair.size == 1) Box(Modifier.weight(1f)) }
            }
            }
            SideButton(if (copied) tr("Copied") else tr("Copy"), Modifier.fillMaxWidth()) { copyText(activity, SEED_LABEL, list.joinToString(" "), secret = true); copied = true }
        }
    }
}

private val SEED_LABEL: String get() = tr("Seed words")
