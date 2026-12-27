package haveno.mobile.app.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.app.BuildConfig
import haveno.mobile.app.MainActivity
import haveno.mobile.app.R
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Plan
import haveno.mobile.app.session.Link
import haveno.mobile.app.session.Op
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.HavenoClient
import haveno.mobile.core.network.Update
import haveno.mobile.core.trade.Bucket
import haveno.proto.grpc.UrlConnection
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun MoreScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val link by graph.session.link.collectAsStateWithLifecycle()
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    val update by graph.updates.state.collectAsStateWithLifecycle()
    ListPage("More") {
        item {
            Group {
                LinkRow(R.drawable.ic_card_outline, "Payment accounts", "Where you pay from and get paid to") { nav.navigate("accounts") }; Line()
                LinkRow(R.drawable.ic_trending_up_outline, "Market prices") { nav.navigate("market") }
            }
        }
        item {
            Group {
                LinkRow(R.drawable.ic_cloud_download_outline, "Backup", "Save trades, accounts and wallet to a file") { nav.navigate("backup") }; Line()
                LinkRow(R.drawable.ic_key_outline, "Seed words", if (prefs.seedSaved) null else "Not written down yet", badge = if (prefs.seedSaved) null else "To do") { nav.navigate("seed") }; Line()
                LinkRow(R.drawable.ic_lock_closed_outline, "Security", "App lock and account password") { nav.navigate("security") }
            }
        }
        item {
            Group {
                LinkRow(R.drawable.ic_people_outline, "Network", graph.network.title) { nav.navigate("network") }; Line()
                LinkRow(if (prefs.mode == Mode.Remote) R.drawable.ic_link_outline else R.drawable.ic_phone_portrait_outline, "Connection", link.title) { nav.navigate("connection") }; Line()
                if (prefs.mode == Mode.Local) {
                    val new = update.found as? Update.Ready
                    LinkRow(R.drawable.ic_refresh, "Haveno version", if (new != null) "${new.version} is available" else graph.network.release, badge = if (new != null) "New" else null) { nav.navigate("update") }; Line()
                }
                LinkRow(R.drawable.ic_server_outline, "Monero nodes", "Where the wallet gets the blockchain from") { nav.navigate("nodes") }; Line()
                LinkRow(R.drawable.ic_document_text_outline, "Log", "For finding problems") { nav.navigate("logs") }; Line()
                LinkRow(R.drawable.ic_information_circle_outline, "About") { nav.navigate("about") }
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
    var editing by rememberSaveable { mutableStateOf(false) }
    var restoring by rememberSaveable { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    val local = prefs.mode == Mode.Local
    if (editing) { RemoteForm(graph, "Your node", "Save and connect", { editing = false }) { editing = false; graph.session.retryNow() }; return }
    if (restoring) { SeedForm(graph, "Restore from seed", { restoring = false }) { restoring = false; graph.settings.update { copy(plan = Plan.Seed) } }; return }
    ScrollPage("Connection", { nav.popBackStack() }) {
        val now = link
        val mood = when (now) { is Link.Working -> Mood.Accent; Link.Ready -> Mood.Good; else -> Mood.Warn }
        Panel(color = mood.wash) {
            Text(now.title, style = MaterialTheme.typography.headlineMedium, color = mood.ink)
            if (now.detail.isNotEmpty()) Body(now.detail)
            if (now is Link.Working) Progress(now.progress, Modifier.padding(top = 6.dp))
            if (now is Link.Problem) SideButton("Try now") { graph.session.retryNow() }
            if (now is Link.Off) MainButton("Start Haveno") { graph.startNode() }
        }
        if (now is Link.NeedsPassword) {
            var password by remember { mutableStateOf("") }
            Entry(password, { password = it }, "Account password", error = if (now.wrong) "That was not the right password" else null, keyboard = KeyboardType.Password)
            MainButton("Unlock", enabled = password.isNotEmpty()) { graph.session.submitPassword(password); password = "" }
        }
        if (now is Link.NeedsAccount) {
            MainButton("Create a new wallet") { graph.settings.update { copy(plan = Plan.Create) } }
            SideButton("Restore from seed words", Modifier.fillMaxWidth()) { restoring = true }
        }
        if (local) {
            BatteryPanel()
            if (now !is Link.Off) Group { LinkRow(R.drawable.ic_power_outline, "Stop Haveno", "Saves everything and goes offline until you start it again", mood = Mood.Bad) { stopping = true } }
            Small("Haveno ${graph.network.release} runs on this phone. It starts again after a reboot unless you stop it.")
        } else Group {
            LinkRow(R.drawable.ic_create_outline, "Change address or password", prefs.remoteUrl) { editing = true }
        }
        Group {
            LinkRow(R.drawable.ic_server_outline, "Monero nodes", "Choose another one if the wallet does not catch up") { nav.navigate("nodes") }; Line()
            LinkRow(R.drawable.ic_document_text_outline, "Show log") { nav.navigate("logs") }
        }
    }
    if (stopping) {
        val open = ledger.openTrades()
        Confirm("Stop Haveno?", openTradesText(open) + (if (open > 0) "They do not move on while Haveno is stopped, and their deadlines keep running. " else "") + "Your offers go offline until you start it again.", "Stop", { stopping = false }, danger = open > 0) { graph.stopNode() }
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
    fun run(label: String, block: suspend HavenoClient.() -> Unit) = session.operations.start(key, label) { session.need().block() }
    if (adding) {
        var url by rememberSaveable { mutableStateOf("") }; var user by rememberSaveable { mutableStateOf("") }; var password by remember { mutableStateOf("") }
        val full = url.trim().let { if (it.isNotEmpty() && "://" !in it) "http://$it" else it }
        val ok = Regex("https?://[^/\\s:]+(:\\d{1,5})?/?").matches(full)
        ScrollPage("Add Monero node", { adding = false }, bottom = { MainButton("Add", enabled = ok && connected) { run("Adding") { addMoneroNode(full.trimEnd('/'), user.trim(), password) }; adding = false } }) {
            Entry(url, { url = it }, "Address", keyboard = KeyboardType.Uri, hint = "For example 192.168.1.10:18081 or node.example.org:18089", error = if (url.isNotBlank() && !ok) "Write it as host:port" else null)
            Entry(user, { user = it }, "User name (optional)"); Entry(password, { password = it }, "Password (optional)", keyboard = KeyboardType.Password)
        }
        return
    }
    ListPage("Monero nodes", { nav.popBackStack() }, bottom = { MainButton("Add node", enabled = connected) { adding = true } }) {
        item { Body("A node sends your wallet the blockchain. It cannot see your balance, but it can be slow or offline.", color = palette.soft) }
        item { OpNotice(op) { session.operations.clear(key) } }
        if (prefs.mode == Mode.Local) item {
            Panel {
                Toggle("Always use Tor", "Otherwise the node sees your internet address while the wallet catches up. Turn this on after the first start is done: a new wallet loads so much that it often fails over Tor. Applies the next time Haveno starts.", prefs.moneroOverTor) { on -> graph.settings.update { copy(moneroOverTor = on) } }
            }
        }
        item { Freshness(nodes, connected, "Nodes") }
        nodes.value?.let { now ->
            item { Panel { Toggle("Switch automatically", "Use the best available node", now.autoSwitch, enabled = connected && !busy) { on -> run("Saving") { setAutoSwitch(on) } } } }
            item {
                Group { now.all.sortedBy { it.url != now.current }.forEachIndexed { i, node ->
                    if (i > 0) Line()
                    val state = when (node.onlineStatus) { UrlConnection.OnlineStatus.ONLINE -> "Online"; UrlConnection.OnlineStatus.OFFLINE -> "Offline"; else -> "Not checked" }
                    LinkRow(R.drawable.ic_server_outline, node.url.substringAfter("://"), state, badge = if (node.url == now.current) "In use" else null) { if (connected && !busy) selected = node }
                } }
            }
        }
    }
    selected?.let { node ->
        Picker(node.url.substringAfter("://"), listOfNotNull(
            Option("use", "Use this node", "Turns automatic switching off").takeIf { node.url != nodes.value?.current }, Option("remove", "Remove")), null, { selected = null }) {
            if (it == "use") run("Switching") { setAutoSwitch(false); useMoneroNode(node.url) } else run("Removing") { removeMoneroNode(node.url) }
        }
    }
}

@Composable
fun BackupScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val activity = context as MainActivity
    val ledger by graph.session.ledgerState.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf(false) }
    var saved by rememberSaveable { mutableStateOf(false) }
    val key = "backup"; val op = operation(key)
    OnDone(key) { saved = true }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) graph.session.operations.start(key, "Saving backup") {
            val client = graph.session.need()
            withContext(Dispatchers.IO) {
                // written to a private file first, so a broken connection never leaves half a backup that looks whole
                val temporary = File(context.cacheDir, "backup.zip")
                try {
                    temporary.outputStream().use { out ->
                        var size = 0L
                        client.backupAccount().collect { it.writeTo(out); size += it.size(); graph.session.operations.relabel(key, "Saving backup, ${size / 1_000_000} MB") }
                    }
                    if (temporary.length() < 100) throw DaemonError(DaemonError.Kind.Rejected, "The node sent an empty backup")
                    java.util.zip.ZipFile(temporary).use { if (it.size() == 0) throw DaemonError(DaemonError.Kind.Rejected, "The backup has no content") }
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { out -> temporary.inputStream().use { it.copyTo(out) } }
                } catch (t: Throwable) {
                    runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
                    throw t
                } finally { temporary.delete() }
            }
        }
    }
    if (shown) Secret()
    ScrollPage("Backup", { nav.popBackStack() }, bottom = {
        MainButton((op as? Op.Running)?.label ?: "Save backup file", enabled = connected(), busy = op is Op.Running) { saved = false; create.launch("haveno-backup-${graph.network.name.filter(Char::isLetterOrDigit).lowercase()}-${LocalDate.now()}.zip") }
    }) {
        OpNotice(op) { graph.session.operations.clear(key) }
        if (op is Op.Running) Notice("Haveno first closes the wallet, which can take a few minutes. Leave the app installed and running; you can look at other screens.", Mood.Accent, "Making the backup")
        if (saved) Notice("Move the file somewhere outside this phone.", Mood.Good, "Backup saved")
        Notice("This backup covers only the currently selected network (${graph.network.name}).", Mood.Warn)
        Body("The file holds your trades, disputes, payment accounts and wallet. Make a new one whenever a trade starts, because older files do not contain it.")
        if (ledger.trades.values.any { it.bucket == Bucket.Open && !it.view.finished }) Notice("You have open trades. A backup taken now can bring them back.", Mood.Accent)
        Panel {
            Text("Account password", style = MaterialTheme.typography.titleMedium)
            Body("You need it to open the backup, on this or another phone. Write it down and keep it apart from the file.", color = palette.soft)
            val password = remember(shown) { if (shown) graph.settings.accountPassword else null }
            if (shown) Fact("Password", password ?: "Not stored on this phone", mono = true)
            SideButton(if (shown) "Hide" else "Show password") {
                if (shown) shown = false else if (activity.canLock) activity.authenticate("Show the account password") { shown = true } else shown = true
            }
        }
        Small("The account is locked for a moment while the backup is made. To restore one, install the app fresh, pick ${graph.network.name} and choose “Restore a backup file”.")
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
    OnDone(key) { first = ""; second = ""; changed = true }
    ScrollPage("Security", { nav.popBackStack() }) {
        Panel {
            Toggle("Lock the app", if (activity.canLock) "Ask for your fingerprint, face or phone PIN" else "Set a screen lock on your phone first", settings.appLock, enabled = activity.canLock || settings.appLock) { on ->
                activity.authenticate(if (on) "Turn the app lock on" else "Turn the app lock off", { problem = it }) { problem = null; graph.hub.settings.setAppLock(on) }
            }
            problem?.let { Small(it, color = palette.bad) }
        }
        OpNotice(op) { graph.session.operations.clear(key) }
        if (changed) Notice("Backups made before still open with the old password.", Mood.Good, "Password changed")
        Panel {
            Text("Account password", style = MaterialTheme.typography.titleMedium)
            Body("Protects your wallet and data on the node, and opens your backups. The app made up a random one and enters it for you. You can choose your own.", color = palette.soft)
            Entry(first, { first = it; changed = false }, "New password", keyboard = KeyboardType.Password, hint = "At least 8 characters")
            Entry(second, { second = it }, "Repeat it", keyboard = KeyboardType.Password, error = if (second.isNotEmpty() && first != second) "Not the same" else null)
            MainButton("Change password", enabled = connected() && first.length >= 8 && first == second, busy = op is Op.Running) {
                val new = first
                graph.session.operations.start(key, "Changing") {
                    val old = graph.settings.accountPassword ?: throw DaemonError(DaemonError.Kind.Rejected, "The current password is not stored on this phone")
                    // kept next to the old one until confirmed, so a lost answer cannot lock anyone out
                    graph.settings.nextAccountPassword = new
                    graph.session.need().changePassword(old, new)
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
    Page("Log", { nav.popBackStack() }, actions = {
        IconAction(R.drawable.ic_share_outline, "Share log") {
            val file = File(File(context.cacheDir, "shared").apply { mkdirs() }, "haveno-log.txt").apply { writeText(graph.log.snapshot().joinToString("\n")) }
            val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        }
    }) { inner ->
        SelectionContainer(Modifier.padding(inner).fillMaxSize()) {
            LazyColumn(state = state, contentPadding = PaddingValues(12.dp)) {
                item { Small("May contain trade IDs and node addresses. Look through it before you share it.", Modifier.padding(bottom = 8.dp)) }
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
    ScrollPage("About", { nav.popBackStack() }) {
        Panel {
            Fact("App", BuildConfig.VERSION_NAME)
            Fact("Haveno node", version ?: "not connected")
            Fact("Network", graph.network.title)
        }
        Body("Haveno is free software for trading Monero without a company in between. This app shows and controls a Haveno node; nobody operates it for you.", color = palette.soft)
        Group { LinkRow(R.drawable.ic_link_outline, "Project page", BuildConfig.APP_LINK.substringAfter("://")) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.APP_LINK))) } } }
        Notice(NOT_AFFILIATED)
        Small("Icons: Ionicons (MIT). proot (GPL-2.0) runs the node on this phone.")
    }
}
