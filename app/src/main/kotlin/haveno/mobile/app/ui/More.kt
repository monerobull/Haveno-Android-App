package haveno.mobile.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import haveno.mobile.app.BuildConfig
import haveno.mobile.app.MainActivity
import haveno.mobile.app.R
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Plan
import haveno.mobile.app.data.Tongue
import haveno.mobile.app.session.Link
import haveno.mobile.app.session.Op
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.HavenoClient
import haveno.mobile.core.network.Update
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Bucket
import haveno.proto.grpc.UrlConnection
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun MoreScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val link by graph.session.link.collectAsStateWithLifecycle()
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    val update by graph.updates.state.collectAsStateWithLifecycle()
    val desktop = onDesktop()
    var language by remember { mutableStateOf(false) }
    if (language) LanguagePicker(graph.hub) { language = false }
    val newApp by graph.appUpdates.found.collectAsStateWithLifecycle(null)
    ListPage(tr("More")) {
        newApp?.let { version -> item { AppUpdateNotice(version, prefs.mode == Mode.Local) } }
        item {
            Group {
                LinkRow(R.drawable.ic_card_outline, tr("Payment accounts"), tr("Where you pay from and get paid to")) { nav.navigate("accounts") }; Line()
                LinkRow(R.drawable.ic_trending_up_outline, tr("Market prices")) { nav.navigate("market") }
            }
        }
        item {
            Group {
                LinkRow(R.drawable.ic_cloud_download_outline, tr("Backup"), if (desktop) tr("Made in Haveno on your computer") else tr("Save trades, accounts and wallet to a file")) { nav.navigate("backup") }; Line()
                LinkRow(R.drawable.ic_key_outline, tr("Seed words"), if (desktop) tr("Shown in Haveno on your computer") else if (prefs.seedSaved) null else tr("Not written down yet"), badge = if (prefs.seedSaved || desktop) null else tr("To do")) { nav.navigate("seed") }; Line()
                LinkRow(R.drawable.ic_lock_closed_outline, tr("Security"), if (desktop) tr("App lock") else tr("App lock and account password")) { nav.navigate("security") }
            }
        }
        item {
            Group {
                LinkRow(if (prefs.mode == Mode.Remote) R.drawable.ic_link_outline else R.drawable.ic_phone_portrait_outline, tr("Connection"), link.title) { nav.navigate("connection") }; Line()
                LinkRow(R.drawable.ic_people_outline, tr("Network"), graph.network.title) { nav.navigate("network") }; Line()
                if (prefs.mode == Mode.Local) {
                    val new = update.found as? Update.Ready
                    LinkRow(R.drawable.ic_refresh, tr("Haveno version"), if (new != null) tr("{0} is available", new.version) else graph.network.release, badge = if (new != null) tr("New") else null) { nav.navigate("update") }; Line()
                }
                LinkRow(R.drawable.ic_server_outline, tr("Monero nodes"), tr("Where the wallet gets the blockchain from")) { nav.navigate("nodes") }; Line()
                LinkRow(R.drawable.ic_language_outline, tr("Language"), Tongue.now.title) { language = true }; Line()
                LinkRow(R.drawable.ic_document_text_outline, tr("Log"), tr("For finding problems")) { nav.navigate("logs") }; Line()
                LinkRow(R.drawable.ic_information_circle_outline, tr("About")) { nav.navigate("about") }
            }
        }
    }
}

private fun haveno.mobile.app.session.Session.need(): HavenoClient = client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "Not connected")

@Composable
fun ConnectionScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val link by graph.session.link.collectAsStateWithLifecycle()
    val ledger by graph.session.ledgerState.collectAsStateWithLifecycle()
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    // true for the desktop client, false for a daemon
    var editing by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var restoring by rememberSaveable { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    val local = prefs.mode == Mode.Local
    val strange by graph.strangeNode.collectAsStateWithLifecycle(null)
    val desktop = onDesktop()
    when (editing) {
        true -> { DesktopForm(graph, if (desktop) tr("Pair again") else tr("Pair with your computer"), tr("Save and connect"), { editing = null }) { editing = null; graph.session.pairedAgain() }; return }
        false -> { NodeForm(graph, tr("Your node"), tr("Save and connect"), { editing = null }) { editing = null; graph.session.pairedAgain() }; return }
        null -> {}
    }
    if (restoring) { SeedForm(graph, tr("Restore from seed"), { restoring = false }) { restoring = false; graph.settings.update { copy(plan = Plan.Seed) } }; return }
    ScrollPage(tr("Connection"), { nav.popBackStack() }) {
        val now = link
        val mood = when (now) { is Link.Working -> Mood.Accent; Link.Ready -> Mood.Good; else -> Mood.Warn }
        Panel(color = mood.wash) {
            Text(now.title, style = MaterialTheme.typography.headlineMedium, color = mood.ink)
            if (now.detail.isNotEmpty()) Body(now.detail)
            if (now is Link.Working) Progress(now.progress, Modifier.padding(top = 6.dp))
            if (now is Link.Problem) SideButton(tr("Try now")) { graph.session.retryNow() }
            if (now is Link.Off) MainButton(tr("Start Haveno")) { graph.startNode() }
        }
        strange?.let {
            val seen = it.version == prefs.versionAccepted
            Notice(strangeNodeText(it, desktop), Mood.Warn, strangeNodeTitle(it, desktop), if (seen) null else tr("Show this only here")) { graph.settings.update { copy(versionAccepted = it.version) } }
        }
        if (now is Link.NeedsPassword) {
            var password by remember { mutableStateOf("") }
            if (local) Body(tr("It is the password you wrote down when you made a backup. Without it only the seed words help: on a fresh installation they bring back your money, but not trades, payment accounts or what is locked in trades."), color = palette.soft)
            Entry(password, { password = it }, tr("Account password"), error = if (now.wrong) tr("That was not the right password") else null, keyboard = KeyboardType.Password)
            MainButton(tr("Unlock"), enabled = password.isNotEmpty()) { graph.session.submitPassword(password); password = "" }
        }
        if (now is Link.NeedsAccount) {
            MainButton(tr("Create a new wallet")) { graph.settings.update { copy(plan = Plan.Create) } }
            SideButton(tr("Restore from seed words"), Modifier.fillMaxWidth()) { restoring = true }
        }
        if (local) {
            BatteryPanel()
            if (now !is Link.Off) Group { LinkRow(R.drawable.ic_power_outline, tr("Stop Haveno"), tr("Saves everything and goes offline until you start it again"), mood = Mood.Bad) { stopping = true } }
            Small(tr("Haveno {0} runs on this phone. It starts again after a reboot unless you stop it.", graph.network.release))
        } else Group {
            if (desktop) LinkRow(R.drawable.ic_qr_code_outline, tr("Scan a new code"), prefs.remoteUrl) { editing = true }
            else {
                LinkRow(R.drawable.ic_create_outline, tr("Change address or password"), prefs.remoteUrl) { editing = false }; Line()
                LinkRow(R.drawable.ic_qr_code_outline, tr("Connect to my desktop client")) { editing = true }
            }
        }
        if (!local) {
            if (prefs.ownTor) {
                Panel {
                    Toggle(tr("Always stay connected"), tr("You hear about news within a minute instead of about every 15. Uses more battery and shows a permanent notification. During trades and while an instant crypto offer is online, the app does this anyway."), prefs.alwaysConnected) { on ->
                        graph.settings.update { copy(alwaysConnected = on) }
                    }
                }
                BatteryPanel(tr("Android can keep the app from staying connected unless you allow it to run in the background."))
            }
            else if (prefs.oldOrbot) Small(if (desktop) tr("This connection uses Orbot. The app now has its own Tor: scan a new code to use it.") else tr("This connection uses Orbot. The app now has its own Tor: choose it with the address and password."))
        }
        Group {
            LinkRow(R.drawable.ic_server_outline, tr("Monero nodes"), if (desktop) tr("Chosen in Haveno on your computer") else tr("Choose another one if the wallet does not catch up")) { nav.navigate("nodes") }; Line()
            LinkRow(R.drawable.ic_document_text_outline, tr("Show log")) { nav.navigate("logs") }
        }
    }
    if (stopping) {
        val open = ledger.openTrades()
        Confirm(tr("Stop Haveno?"), openTradesText(open) + (if (open > 0) tr("They do not move on while Haveno is stopped, and their deadlines keep running. ") else "") + tr("Your offers go offline until you start it again."), tr("Stop"), { stopping = false }, danger = open > 0) { graph.stopNode() }
    }
}

@Composable
fun NodesScreen() {
    val graph = LocalGraph.current
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    val session = graph.session
    val nav = LocalNav.current
    val nodes by session.nodes.state.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<UrlConnection?>(null) }
    val key = "nodes"; val op = operation(key); val busy = op is Op.Running
    val connected = connected()
    val desktop = onDesktop()
    fun run(label: String, block: suspend HavenoClient.() -> Unit) = session.operations.start(key, label) { session.need().block() }
    if (adding) {
        var url by rememberSaveable { mutableStateOf("") }; var user by rememberSaveable { mutableStateOf("") }; var password by remember { mutableStateOf("") }
        val full = url.trim().let { if (it.isNotEmpty() && "://" !in it) "http://$it" else it }
        val ok = Regex("https?://[^/\\s:]+(:\\d{1,5})?/?").matches(full)
        ScrollPage(tr("Add Monero node"), { adding = false }, bottom = { MainButton(tr("Add"), enabled = ok && connected) { run(tr("Adding")) { addMoneroNode(full.trimEnd('/'), user.trim(), password) }; adding = false } }) {
            Entry(url, { url = it }, tr("Address"), keyboard = KeyboardType.Uri, hint = tr("For example 192.168.1.10:18081 or node.example.org:18089"), error = if (url.isNotBlank() && !ok) tr("Write it as host:port") else null)
            Entry(user, { user = it }, tr("User name (optional)")); Entry(password, { password = it }, tr("Password (optional)"), keyboard = KeyboardType.Password)
        }
        return
    }
    ListPage(tr("Monero nodes"), { nav.popBackStack() }, bottom = if (desktop) null else ({ MainButton(tr("Add node"), enabled = connected) { adding = true } })) {
        item { Body(tr("A node sends your wallet the blockchain. It cannot see your balance, but it can be slow or offline."), color = palette.soft) }
        if (desktop) item { Notice(tr("You choose the node in Haveno on your computer. Here you see which one it uses.")) }
        item { OpNotice(op) { session.operations.clear(key) } }
        if (prefs.mode == Mode.Local) item {
            Panel {
                Toggle(tr("Always use Tor"), tr("Otherwise the node sees your internet address while the wallet catches up. Turn this on after the first start is done: a new wallet loads so much that it often fails over Tor. Applies the next time Haveno starts."), prefs.moneroOverTor) { on -> graph.settings.update { copy(moneroOverTor = on) } }
            }
        }
        item { Freshness(nodes, connected, tr("Nodes")) }
        nodes.value?.let { now ->
            item { Panel { Toggle(tr("Switch automatically"), tr("Use the best available node"), now.autoSwitch, enabled = connected && !busy && !desktop) { on -> run(tr("Saving")) { setAutoSwitch(on) } } } }
            item {
                Group { now.all.sortedBy { it.url != now.current }.forEachIndexed { i, node ->
                    if (i > 0) Line()
                    val state = when (node.onlineStatus) { UrlConnection.OnlineStatus.ONLINE -> tr("Online"); UrlConnection.OnlineStatus.OFFLINE -> tr("Offline"); else -> tr("Not checked") }
                    LinkRow(R.drawable.ic_server_outline, node.url.substringAfter("://"), state, badge = if (node.url == now.current) tr("In use") else null) { if (connected && !busy && !desktop) selected = node }
                } }
            }
        }
    }
    selected?.let { node ->
        Picker(node.url.substringAfter("://"), listOfNotNull(
            Option("use", tr("Use this node"), tr("Turns automatic switching off")).takeIf { node.url != nodes.value?.current }, Option("remove", tr("Remove"))), null, { selected = null }) {
            if (it == "use") run(tr("Switching")) { setAutoSwitch(false); useMoneroNode(node.url) } else run(tr("Removing")) { removeMoneroNode(node.url) }
        }
    }
}

@Composable
fun BackupScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    if (onDesktop()) {
        ScrollPage(tr("Backup"), { nav.popBackStack() }) {
            Body(tr("Your trades, payment accounts and wallet are on your computer, so you make backups there: in Haveno, under Account, Backup."))
        }
        return
    }
    val context = LocalContext.current
    val activity = context as MainActivity
    val ledger by graph.session.ledgerState.collectAsStateWithLifecycle()
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    val lost by graph.session.passwordLost.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf(false) }
    var copied by remember(shown) { mutableStateOf(false) }
    // never saved, like everything that shows a secret
    var confirming by remember { mutableStateOf(false) }
    var saved by rememberSaveable { mutableStateOf(false) }
    val key = "backup"; val op = operation(key)
    OnDone(key) { saved = true }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) graph.session.operations.start(key, tr("Saving backup")) {
            val client = graph.session.need()
            withContext(Dispatchers.IO) {
                // written to a private file first, so a broken connection never leaves half a backup that looks whole
                val temporary = File(context.cacheDir, "backup.zip")
                try {
                    temporary.outputStream().use { out ->
                        var size = 0L
                        client.backupAccount().collect { it.writeTo(out); size += it.size(); graph.session.operations.relabel(key, tr("Saving backup, {0} MB", size / 1_000_000)) }
                    }
                    if (temporary.length() < 100) throw DaemonError(DaemonError.Kind.Rejected, tr("The node sent an empty backup"))
                    java.util.zip.ZipFile(temporary).use { if (it.size() == 0) throw DaemonError(DaemonError.Kind.Rejected, tr("The backup has no content")) }
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { out -> temporary.inputStream().use { it.copyTo(out) } }
                } catch (t: Throwable) {
                    runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
                    throw t
                } finally { temporary.delete() }
            }
        }
    }
    fun pickFile() { saved = false; create.launch("haveno-backup-${graph.network.name.filter(Char::isLetterOrDigit).lowercase()}-${LocalDate.now()}.zip") }
    if (confirming) { PasswordStep({ confirming = false }) { confirming = false; pickFile() }; return }
    val known = remember(prefs, lost) { graph.settings.accountPassword != null }
    if (shown) Secret()
    ScrollPage(tr("Backup"), { nav.popBackStack() }, bottom = {
        MainButton((op as? Op.Running)?.label ?: tr("Save backup file"), enabled = connected(), busy = op is Op.Running) {
            if (prefs.passwordSaved) pickFile()
            else if (known && activity.canLock) activity.authenticate(tr("Show the account password")) { confirming = true } else confirming = true
        }
    }) {
        OpNotice(op) { graph.session.operations.clear(key) }
        if (lost) Notice(passwordLostText(), Mood.Bad, passwordLostTitle(), tr("Show seed words")) { nav.navigate("seed") }
        if (op is Op.Running) Notice(tr("Haveno first closes the wallet, which can take a few minutes. Leave the app installed and running; you can look at other screens."), Mood.Accent, tr("Making the backup"))
        if (saved) Notice(tr("Move the file somewhere outside this phone."), Mood.Good, tr("Backup saved"))
        Notice(tr("This backup covers only the currently selected network ({0}).", graph.network.name), Mood.Warn)
        Body(tr("The file holds your trades, disputes, payment accounts and wallet. Make a new one whenever a trade starts, because older files do not contain it."))
        if (ledger.trades.values.any { it.bucket == Bucket.Open && !it.view.finished }) Notice(tr("You have open trades. A backup taken now can bring them back."), Mood.Accent)
        Panel {
            Text(tr("Account password"), style = MaterialTheme.typography.titleMedium)
            Body(tr("You need it to open the backup, on this or another phone. Write it down and keep it apart from the file."), color = palette.soft)
            if (prefs.mode == Mode.Remote) Body(nodePasswordText(known), color = palette.soft)
            else if (!known && !lost) Body(tr("The app makes one up when it creates your wallet."), color = palette.soft)
            val password = remember(shown) { if (shown) graph.settings.accountPassword else null }
            password?.let { Fact(tr("Password"), it, mono = true) }
            if (known) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SideButton(if (shown) tr("Hide") else tr("Show password")) {
                    if (shown) shown = false else if (activity.canLock) activity.authenticate(tr("Show the account password")) { shown = true } else shown = true
                }
                password?.let { SideButton(if (copied) tr("Copied") else tr("Copy")) { copyText(context, tr("Account password"), it, secret = true); copied = true } }
            }
        }
        Small(tr("The account is locked for a moment while the backup is made. To restore one, install the app fresh, pick {0} and choose “Restore a backup file”.", graph.network.name))
    }
}

private fun nodePasswordText(known: Boolean) =
    if (known) tr("This is what the app saved for your node. If you unlock the node with another password, that one counts.")
    else tr("It is the password you unlock your node with. The app never needed it, so it cannot show it. If your node has none, leave the field empty when you restore the backup.")

/** Comes before the first backup, and again after the password was changed: without the password the file is worthless. */
@Composable
private fun PasswordStep(onBack: () -> Unit, onDone: () -> Unit) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val remote = remember { graph.settings.now.mode == Mode.Remote }
    val password = remember { graph.settings.accountPassword }
    val label = tr("Account password")
    var noted by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    BackHandler(onBack = onBack)
    Secret()
    ScrollPage(label, onBack, bottom = {
        MainButton(tr("Choose where to save"), enabled = noted) {
            if (copied) forgetCopied(context, label)
            if (password != null || remote) graph.settings.update { copy(passwordSaved = true) }
            onDone()
        }
    }) {
        Body(tr("You need this password to restore the backup, on this or another phone. It is not in the file, and nobody can recover it for you."))
        if (password != null) Panel {
            Text(password, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace))
            SideButton(if (copied) tr("Copied") else tr("Copy"), Modifier.fillMaxWidth()) { copyText(context, label, password, secret = true); copied = true }
        }
        if (remote) Body(nodePasswordText(password != null), color = palette.soft)
        else if (password == null) Notice(tr("This phone can no longer read the password. The backup only helps you if you wrote it down before."), Mood.Bad)
        CheckRow(when {
            password != null -> tr("I wrote the password down and keep it apart from the backup file")
            remote -> tr("I know the password, or my node has none")
            else -> tr("I wrote the password down before")
        }, noted) { noted = it }
    }
}

@Composable
fun SecurityScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val activity = LocalContext.current as MainActivity
    val settings by graph.hub.settings.state.collectAsStateWithLifecycle()
    var problem by remember { mutableStateOf<String?>(null) }
    var first by remember { mutableStateOf("") }; var second by remember { mutableStateOf("") }
    val key = "password"; val op = operation(key)
    var changed by rememberSaveable { mutableStateOf(false) }
    // The app only knows the password if it made it up or opened the account with it. What it saved can also belong to another node.
    var ask by rememberSaveable { mutableStateOf(graph.settings.accountPassword == null) }
    var current by remember { mutableStateOf("") }; var wrong by rememberSaveable { mutableStateOf(false) }
    val remote = graph.settings.now.mode == Mode.Remote
    val manager = LocalAutofillManager.current
    // only a password that is really in use is offered for saving, and it has to be still there at that moment
    OnDone(key) { changed = true; ask = false; wrong = false; manager?.commit() }
    LaunchedEffect(changed) { if (changed) { delay(500); first = ""; second = ""; current = "" } }
    // What was typed but not used is nothing to save. This has to happen before the fields disappear, because Android takes that for the end of the input.
    DisposableEffect(manager) {
        val here = nav.currentDestination
        val leaving = NavController.OnDestinationChangedListener { _, destination, _ -> if (destination != here) manager?.cancel() }
        nav.addOnDestinationChangedListener(leaving)
        onDispose { nav.removeOnDestinationChangedListener(leaving); manager?.cancel() }
    }
    ScrollPage(tr("Security"), { nav.popBackStack() }) {
        Panel {
            Toggle(tr("Lock the app"), if (activity.canLock) tr("Ask for your fingerprint, face or phone PIN") else tr("Set a screen lock on your phone first"), settings.appLock, enabled = activity.canLock || settings.appLock) { on ->
                activity.authenticate(if (on) tr("Turn the app lock on") else tr("Turn the app lock off"), { problem = it }) { problem = null; graph.hub.settings.setAppLock(on) }
            }
            problem?.let { Small(it, color = palette.bad) }
        }
        if (onDesktop()) {
            Panel {
                Text(tr("Account password"), style = MaterialTheme.typography.titleMedium)
                Body(tr("You change it in Haveno on your computer, under Account."), color = palette.soft)
            }
            Notice(tr("Open Haveno on your computer, go to Account, Mobile and choose “New code”. After that the lost phone can no longer reach your wallet."), title = tr("If you lose this phone"))
            return@ScrollPage
        }
        OpNotice(op) { graph.session.operations.clear(key) }
        if (changed) Notice(tr("Backups made before still open with the old password."), Mood.Good, tr("Password changed"))
        Panel {
            Text(tr("Account password"), style = MaterialTheme.typography.titleMedium)
            Body(if (ask) tr("Protects your wallet and data on the node, and opens your backups. The app does not know the current one, so enter it too.")
                else tr("Protects your wallet and data on the node, and opens your backups. The app knows the current one and enters it for you. You can choose your own."), color = palette.soft)
            if (ask) Entry(current, { current = it; wrong = false; changed = false }, tr("Current password"), keyboard = KeyboardType.Password,
                error = if (wrong) tr("That is not the current password") else null, hint = if (remote) tr("Leave empty if there is none") else null)
            Entry(first, { first = it; changed = false }, tr("New password"), forPasswordManager = true, keyboard = KeyboardType.Password, hint = tr("At least 8 characters"))
            Entry(second, { second = it }, tr("Repeat it"), forPasswordManager = true, keyboard = KeyboardType.Password, error = if (second.isNotEmpty() && first != second) tr("Not the same") else null)
            MainButton(tr("Change password"), enabled = connected() && first.length >= 8 && first == second && (!ask || remote || current.isNotEmpty()), busy = op is Op.Running) {
                val new = first; val typed = current.takeIf { ask }
                graph.session.operations.start(key, tr("Changing")) {
                    val old = (if (typed != null) typed else graph.settings.accountPassword) ?: throw DaemonError(DaemonError.Kind.Rejected, tr("The current password is not stored on this phone"))
                    // kept next to the old one until confirmed, so a lost answer cannot lock anyone out
                    val unconfirmed = graph.settings.nextAccountPassword
                    graph.settings.nextAccountPassword = new
                    try {
                        graph.session.need().changePassword(old, new)
                    } catch (e: DaemonError) {
                        if (e.kind != DaemonError.Kind.Rejected || e.message?.contains("Incorrect password") != true) throw e
                        // Nothing was changed now. An earlier change whose answer got lost may have worked, so that password has to stay.
                        graph.settings.nextAccountPassword = unconfirmed
                        ask = true; wrong = typed != null
                        throw DaemonError(DaemonError.Kind.Rejected, if (typed != null) tr("That is not the current password") else tr("The password saved on this phone is not the current one. Enter the current one."))
                    }
                    graph.settings.accountPassword = new
                    graph.settings.nextAccountPassword = null
                }
            }
        }
    }
}

@Composable
fun LogsScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val count by graph.log.count.collectAsStateWithLifecycle()
    val lines = remember(count / 5) { graph.log.snapshot() }
    val state = rememberLazyListState()
    LaunchedEffect(Unit) { if (lines.isNotEmpty()) state.scrollToItem(lines.size - 1) }
    Page(tr("Log"), { nav.popBackStack() }, actions = {
        IconAction(R.drawable.ic_share_outline, tr("Share log")) {
            val file = File(File(context.cacheDir, "shared").apply { mkdirs() }, "haveno-log.txt").apply { writeText(graph.log.snapshot().joinToString("\n")) }
            val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        }
    }) { inner ->
        SelectionContainer(Modifier.padding(inner).fillMaxSize()) {
            LazyColumn(state = state, contentPadding = PaddingValues(12.dp)) {
                item { Small(tr("May contain trade IDs and node addresses. Look through it before you share it."), Modifier.padding(bottom = 8.dp)) }
                items(lines) { Text(it, Modifier.horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = if (" ERROR " in it || "[err]" in it) palette.bad else if (" WARN " in it || "[warn]" in it) palette.warn else palette.soft, maxLines = 1) }
            }
        }
    }
}

@Composable
fun AboutScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val client by graph.session.client.collectAsStateWithLifecycle()
    var version by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(client) { client?.let { version = runCatching { it.version() }.getOrNull() } }
    val app by graph.hub.settings.state.collectAsStateWithLifecycle()
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    val newApp by graph.appUpdates.found.collectAsStateWithLifecycle(null)
    ScrollPage(tr("About"), { nav.popBackStack() }) {
        newApp?.let { AppUpdateNotice(it, prefs.mode == Mode.Local) }
        Panel {
            Fact(tr("App"), BuildConfig.VERSION_NAME)
            Fact(tr("Haveno node"), version ?: tr("not connected"))
            Fact(tr("Network"), graph.network.title)
        }
        Body(tr("Haveno is free software for trading Monero without a company in between. This app shows and controls a Haveno node; nobody operates it for you."), color = palette.soft)
        Group { LinkRow(R.drawable.ic_link_outline, tr("Project page"), BuildConfig.APP_LINK.substringAfter("://")) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.APP_LINK))) } } }
        // for the node on this phone it is on the page of the Haveno version
        if (prefs.mode == Mode.Remote) Panel { Toggle(tr("Check once a day"), if (prefs.desktop) tr("Asks GitHub for new versions of this app, and which Haveno versions work with it. The question goes through the same proxy as the connection to your computer.") else tr("Asks GitHub for new versions of this app, and which Haveno versions work with it. The question goes through the same proxy as the connection to your node."), app.checkUpdates) { graph.hub.settings.setCheckUpdates(it) } }
        Notice(NOT_AFFILIATED)
        Small(tr("Icons: Ionicons (MIT). proot (GPL-2.0) runs the node on this phone. Tor (BSD) connects to your computer."))
    }
}
