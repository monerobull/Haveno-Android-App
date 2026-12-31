package haveno.mobile.app.ui

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import haveno.mobile.app.Graph
import haveno.mobile.app.R
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Plan
import haveno.mobile.app.data.Settings
import haveno.mobile.app.data.Way
import haveno.mobile.app.runtime.Artifact
import haveno.mobile.app.session.Session
import haveno.mobile.core.client.Endpoint
import haveno.mobile.core.client.Pairing
import haveno.mobile.core.network.HavenoVersion
import haveno.mobile.core.network.Network
import haveno.mobile.core.network.Update
import haveno.mobile.core.text.tr
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SetupStep { Welcome, Desktop, Node, Wallet, Seed, Backup, Ready }

@Composable
fun Setup() {
    val graph = LocalGraph.current
    var step by rememberSaveable { mutableStateOf(if (KeptBackup.isFor(graph)) SetupStep.Backup else SetupStep.Welcome) }
    var remote by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var plan by rememberSaveable { mutableStateOf(if (KeptBackup.isFor(graph)) Plan.Backup else Plan.Create) }
    fun back() {
        step = when (step) {
            SetupStep.Desktop, SetupStep.Node, SetupStep.Wallet, SetupStep.Welcome -> SetupStep.Welcome
            SetupStep.Seed, SetupStep.Backup -> SetupStep.Wallet
            SetupStep.Ready -> if (!remote) SetupStep.Wallet else if (graph.settings.now.desktop) SetupStep.Desktop else SetupStep.Node
        }
    }
    BackHandler { if (step == SetupStep.Welcome) graph.hub.choose(null) else back() }
    when (step) {
        SetupStep.Welcome -> Welcome({ graph.hub.choose(null) }, { remote = false; step = SetupStep.Wallet }, { remote = true; step = SetupStep.Desktop }, advanced, { advanced = it }) { remote = true; step = SetupStep.Node }
        SetupStep.Desktop -> DesktopForm(graph, tr("Pair with your computer"), tr("Continue"), ::back) { step = SetupStep.Ready }
        SetupStep.Node -> NodeForm(graph, tr("Connect to your node"), tr("Continue"), ::back) { step = SetupStep.Ready }
        SetupStep.Wallet -> WalletChoice(::back) { plan = it; BackupPassword.value = null; step = when (it) { Plan.Seed -> SetupStep.Seed; Plan.Backup -> SetupStep.Backup; else -> SetupStep.Ready } }
        SetupStep.Seed -> SeedForm(graph, tr("Restore from seed"), ::back) { step = SetupStep.Ready }
        SetupStep.Backup -> BackupChoice(graph, ::back) { step = SetupStep.Ready }
        SetupStep.Ready -> ReadyStep(remote, ::back) {
            if (remote) graph.settings.update { copy(mode = Mode.Remote, plan = Plan.None, sizeAccepted = true) }
            else {
                graph.settings.update { copy(mode = Mode.Local, plan = plan, sizeAccepted = true, seedSaved = plan != Plan.Create) }
                BackupPassword.value?.let { graph.settings.accountPassword = it; BackupPassword.value = null }
                graph.startNode()
            }
        }
    }
}

@Composable
private fun Welcome(onBack: () -> Unit, onLocal: () -> Unit, onDesktop: () -> Unit, advanced: Boolean, onAdvanced: (Boolean) -> Unit, onNode: () -> Unit) = ScrollPage(LocalGraph.current.network.title, onBack) {
    val installer = LocalGraph.current.backend.installer
    val (megabytes, first) = remember { installer.downloadBytes / 1_000_000 to installer.first }
    Logo(LocalGraph.current.network, 72.dp)
    Text(tr("Trade Monero directly with other people"), style = MaterialTheme.typography.headlineMedium)
    Body(tr("Haveno has no company in the middle. Your app talks to other traders over Tor, and both sides lock a deposit until the trade is done."), color = palette.soft)
    Spacer(Modifier.size(4.dp))
    Panel(onClick = onLocal) {
        Text(tr("Run on this phone"), style = MaterialTheme.typography.titleMedium)
        Body(tr("Everything stays on your phone. Downloads {0} MB once and needs {1} of storage. Works best if the phone may keep it running.", megabytes, Artifact.spaceText(first)), color = palette.soft)
        if (!Artifact.supported) Tag(tr("Needs a 64-bit phone"), Mood.Warn)
    }
    Panel(onClick = onDesktop) {
        Text(tr("Connect to my desktop client"), style = MaterialTheme.typography.titleMedium)
        Body(tr("Use the account you already have in Haveno on your computer. It has to stay on. Light on battery and storage."), color = palette.soft)
    }
    Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable { onAdvanced(!advanced) }
        .semantics { if (advanced) collapse { onAdvanced(false); true } else expand { onAdvanced(true); true } }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(tr("Advanced"), style = MaterialTheme.typography.titleMedium, color = palette.soft)
        Glyph(R.drawable.ic_chevron_down, null, Modifier.rotate(if (advanced) 180f else 0f), palette.soft, 14.dp)
    }
    if (advanced) {
        // may open below the edge of a small screen
        val shown = remember { BringIntoViewRequester() }
        LaunchedEffect(Unit) { shown.bringIntoView() }
        Panel(Modifier.bringIntoViewRequester(shown), onClick = onNode) {
            Text(tr("Connect to my own node"), style = MaterialTheme.typography.titleMedium)
            Body(tr("For people who already run a Haveno node at home or on a server. Light on battery and storage."), color = palette.soft)
        }
    }
}

@Composable
private fun WalletChoice(onBack: () -> Unit, onPick: (Plan) -> Unit) = ScrollPage(tr("Your wallet"), onBack) {
    Body(tr("Haveno uses its own Monero wallet to lock deposits and pay out trades."), color = palette.soft)
    Group {
        LinkRow(R.drawable.ic_add, tr("Create a new wallet"), tr("If you are new to Haveno")) { onPick(Plan.Create) }; Line()
        LinkRow(R.drawable.ic_cloud_download_outline, tr("Restore a backup file"), tr("Brings back trades, payment accounts and the wallet. Also works with backups from the older Haveno app")) { onPick(Plan.Backup) }; Line()
        LinkRow(R.drawable.ic_key_outline, tr("Restore from seed words"), tr("Brings back the money only, not trades or accounts")) { onPick(Plan.Seed) }
    }
}

@Composable
fun SeedForm(graph: Graph, title: String, onBack: () -> Unit, onDone: () -> Unit) {
    Secret()
    var words by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    val list = words.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val parsed = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
    val dateError = if (date.isBlank() || parsed != null && parsed <= LocalDate.now()) null else tr("Write it as 2025-03-31")
    ScrollPage(title, onBack, bottom = {
        MainButton(tr("Continue"), enabled = list.size == 25 && dateError == null) {
            graph.settings.pendingSeed = list.joinToString(" ") + "|" + (parsed?.toString() ?: "")
            onDone()
        }
    }) {
        Body(tr("Enter the 25 words of a Haveno or Monero wallet, in order."), color = palette.soft)
        Entry(words, { words = it }, tr("Seed words"), lines = 4, hint = tr("{0} of 25 words", list.size), keyboard = KeyboardType.Password)
        Entry(date, { date = it }, tr("Wallet created on (optional)"), hint = tr("Year-month-day. Without it the whole blockchain is searched, which takes hours."), error = dateError)
        Notice(tr("Funds locked in open trades cannot be brought back with the seed. If you have a backup file, use that instead."), Mood.Warn)
    }
}

@Composable
private fun BackupChoice(graph: Graph, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun ready() = tr("Backup file ready ({0} MB)", graph.session.backupToRestore.length() / 1_000_000)
    var name by rememberSaveable { mutableStateOf(if (KeptBackup.isFor(graph)) ready() else null) }
    LaunchedEffect(Unit) { KeptBackup.network = null }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var newer by rememberSaveable { mutableStateOf<String?>(null) }
    var looking by remember { mutableStateOf(false) }
    var password by rememberSaveable { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            problem = copyBackup(context, uri, graph.session, graph.network)
            newer = if (problem == null) withContext(Dispatchers.IO) { newerVersion(graph.session.backupToRestore, graph.network) } else null
            name = if (problem == null && newer == null) ready() else null
        }
    }
    Secret()
    ScrollPage(tr("Restore a backup"), onBack, bottom = {
        MainButton(tr("Continue"), enabled = name != null) {
            // stored for the local account; the mode is set in the last step
            BackupPassword.value = password.ifEmpty { Session.LEGACY_PASSWORD }
            onDone()
        }
    }) {
        Body(tr("Choose the backup file you saved from {0}. Backups of other networks do not work here.", graph.network.title), color = palette.soft)
        SideButton(if (name == null) tr("Choose file") else tr("Choose another file")) { pick.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }
        name?.let { Notice(it, Mood.Good) }
        problem?.let { Notice(it, Mood.Bad) }
        newer?.let { version ->
            Notice(tr("It was made with Haveno {0}, but the app would set up {1}, which cannot use newer data. Get the newer version first.", version, graph.network.version), Mood.Warn, tr("This backup is newer"))
            SideButton(if (looking) tr("Looking for it") else tr("Get the newer version"), enabled = !looking) {
                looking = true
                scope.launch {
                    problem = getNewer(graph, version)
                    looking = false
                }
            }
        }
        Entry(password, { password = it }, tr("Account password"), hint = tr("Leave empty for backups from the older Haveno app, or if your node had no password."), keyboard = KeyboardType.Password)
        Notice(tr("Do not keep using the same account in another app or on another device. Two copies running at once can break open trades."), Mood.Warn)
    }
}

/** Handed over to the settings once the mode is known, because passwords are kept per mode. */
object BackupPassword { @Volatile var value: String? = null }

/** The setup starts over with the newer daemon. This tells it to go on with the backup that was chosen before. */
private object KeptBackup {
    @Volatile var network: Network? = null
    fun isFor(graph: Graph) = network?.id == graph.network.id && network?.version == graph.network.version && graph.session.backupToRestore.exists()
}

private suspend fun copyBackup(context: Context, uri: Uri, session: Session, network: Network): String? = withContext(Dispatchers.IO) {
    try {
        val target = session.backupToRestore
        context.contentResolver.openInputStream(uri)!!.use { input -> target.outputStream().use { input.copyTo(it) } }
        val magic = target.inputStream().use { input -> ByteArray(2).also { input.read(it) } }
        val problem = if (magic.decodeToString() != "PK") tr("That is not a Haveno backup. It should be a .zip file.") else wrongNetwork(target, network)
        if (problem != null) target.delete()
        problem
    } catch (e: Exception) {
        tr("The file could not be read: {0}", e.message)
    }
}

/** The version the backup was made with, if it is newer than the daemon. An older daemon would open the data, but no longer save any changes to it. */
private fun newerVersion(backup: File, network: Network): String? = try {
    val made = ZipFile(backup).use { zip -> zip.getEntry("version")?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } } }?.decodeToString()?.trim()?.let(HavenoVersion::parse)
    made?.takeIf { it > HavenoVersion.parse(network.version)!! }?.toString()
} catch (_: IOException) { null }

/** Turns to the newer daemon, which is then loaded instead of the older one. Returns what went wrong. */
private suspend fun getNewer(graph: Graph, version: String): String? = try {
    when (val found = graph.hub.releases.update(graph.network)) {
        is Update.Ready -> if (HavenoVersion.parse(found.network.version)!! < HavenoVersion.parse(version)!!) tr("The newest version that works with this app is {0}. Try again when {1} was checked.", found.version, version)
            else { KeptBackup.network = found.network; graph.hub.change(found.network); null }
        is Update.NeedsApp -> tr("Version {0} needs a newer version of this app.", found.version)
        is Update.Unchecked -> tr("Version {0} was not yet checked with this app. Try again later.", found.version)
        Update.None -> tr("There is no newer version that works with this app.")
    }
} catch (e: IOException) { tr("The newer version could not be found: {0}", e.message) }

/** The daemon would take a backup of the test network for real Monero and the other way round, and then not find the wallet in it. */
private fun wrongNetwork(backup: File, network: Network): String? {
    val folders = ZipFile(backup).use { zip -> zip.entries().asSequence().map { it.name.substringBefore('/').lowercase() }.filter { it.startsWith("xmr_") }.toSet() }
    return if (folders.isEmpty() || network.currencyNetwork.lowercase() in folders) null
    else if (network.test) tr("This backup is not from a testnet, so it does not fit {0}. Go back and pick the network it was made on.", network.title)
    else tr("This backup is not from a mainnet, so it does not fit {0}. Go back and pick the network it was made on.", network.title)
}

/** A code with a key only works once Orbot has the key. Orbot does not let other apps hand it over, so the user has to copy it. */
@Composable
private fun KeyStep(address: String, key: String, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val addressLabel = tr("Address"); val keyLabel = tr("Authorization key")
    var copied by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(onBack = onBack)
    ScrollPage(tr("Add the key to Orbot"), onBack, bottom = {
        MainButton(tr("Orbot has the key")) { copied?.let { forgetCopied(context, it) }; onDone() }
    }) {
        Body(tr("Your computer only answers phones that have its authorization key. Orbot makes the connection, so the key has to go there."))
        Panel {
            Body(tr("1. In Orbot, open More, Client Authorization and tap the plus."))
            Body(tr("2. Copy the address and the key from here into the two fields, then save."))
            for ((label, value) in listOf(addressLabel to address, keyLabel to key))
                SideButton(if (copied == label) tr("{0} copied", label) else tr("Copy {0}", label), Modifier.fillMaxWidth()) { copyText(context, label, value, secret = true); copied = label }
            Body(tr("3. Turn Orbot off and on again."))
        }
        Small(tr("Did you make a new code? It has a new address and a new key, so you can delete the old entry in Orbot."))
    }
}

/** Pairs this phone with Haveno on the user's computer, by scanning its code or by typing it in. */
@Composable
fun DesktopForm(graph: Graph, title: String, action: String, onBack: () -> Unit, onDone: () -> Unit) = RemoteForm(graph, true, title, action, onBack, onDone)

/** Connects to a daemon without a user interface, which a proxy makes reachable as gRPC-Web. */
@Composable
fun NodeForm(graph: Graph, title: String, action: String, onBack: () -> Unit, onDone: () -> Unit) = RemoteForm(graph, false, title, action, onBack, onDone)

@Composable
private fun RemoteForm(graph: Graph, desktop: Boolean, title: String, action: String, onBack: () -> Unit, onDone: () -> Unit) {
    val known = remember { graph.settings.now.desktop == desktop }
    var address by rememberSaveable { mutableStateOf(if (known) graph.settings.now.remoteUrl else "") }
    var password by rememberSaveable { mutableStateOf("") }
    var ownTor by rememberSaveable { mutableStateOf(graph.settings.now.ownTor) }
    var proxy by rememberSaveable { mutableStateOf(graph.settings.now.proxy) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var proxyProblem by rememberSaveable { mutableStateOf<String?>(null) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var key by rememberSaveable { mutableStateOf("") }
    var keyProblem by rememberSaveable { mutableStateOf<String?>(null) }
    var showKey by rememberSaveable { mutableStateOf(false) }
    val hasPassword = known && graph.settings.remotePassword != null
    val hasKey = known && graph.settings.remoteKey != null
    fun take(code: Pairing) {
        address = code.address; password = code.password; key = code.key.orEmpty(); problem = null; keyProblem = null
        // with the code the app knows everything it needs to do without Orbot
        if (graph.settings.now.oldOrbot) ownTor = true
    }
    fun onAddress(text: String) {
        problem = null
        // everything can be pasted in one go, the way the code has it
        Pairing.parse(text)?.let(::take) ?: run { address = text }
    }
    fun submit() {
        val url = Endpoint.parseRemoteUrl(address)
        problem = url.exceptionOrNull()?.message ?: tr("Tor cannot lead to this phone itself. Choose Orbot below and leave the proxy empty.").takeIf { ownTor && url.getOrThrow().host in listOf("127.0.0.1", "localhost") }
        proxyProblem = tr("Write the proxy as host:port").takeIf { !ownTor && proxy.isNotBlank() && Session.proxyAddress(proxy) == null }
        val newKey = key.trim().uppercase()
        keyProblem = tr("A key has 52 letters and digits").takeIf { newKey.isNotEmpty() && !Pairing.isKey(newKey) }
        if (problem != null || proxyProblem != null || keyProblem != null) return
        if (!ownTor && newKey.isNotEmpty() && !showKey) { showKey = true; return }
        val to = url.getOrThrow().toString()
        if (password.isNotEmpty()) graph.settings.remotePassword = password
        // a new address never goes with an old key
        if (newKey.isNotEmpty() || to != graph.settings.now.remoteUrl) graph.settings.remoteKey = newKey.ifEmpty { null }
        graph.settings.update { copy(remoteUrl = to, desktop = desktop, way = if (ownTor) Way.OwnTor else if (oldOrbot && to == remoteUrl) way else Way.Orbot, proxy = if (ownTor) this.proxy else proxy.trim()) }
        onDone()
    }
    Secret()
    if (scanning) {
        ScanScreen(if (desktop) tr("Point the camera at the code on your computer.") else tr("Point the camera at the code of your node."),
            if (desktop) tr("This is not the code from Account, Mobile.") else tr("This is not the code of a Haveno node."), Pairing::parse, { scanning = false }) { code ->
            take(code); scanning = false
            submit()
        }
        return
    }
    if (showKey) { KeyStep(address, key.trim().uppercase(), { showKey = false }) { submit() }; return }
    ScrollPage(title, onBack, bottom = if (address.isBlank()) null else ({
        MainButton(action, enabled = password.isNotEmpty() || hasPassword) { submit() }
    })) {
        Panel {
            val steps = listOfNotNull(tr("Install Orbot on this phone and turn it on.").takeIf { !ownTor }) + if (desktop) listOf(
                tr("Open the desktop client of {0} on your computer and go to Account, Mobile.", graph.network.title),
                tr("Choose “Enable mobile access”, then “Show code”."), tr("Scan the code."),
            ) else listOf(tr("Start your node. It shows a QR code with its address and password."), tr("Scan the code."))
            steps.forEachIndexed { i, step -> Body("${i + 1}. $step") }
            if (desktop) Small(tr("If there is no Mobile page, your desktop client is too old for this."))
        }
        // with an address the button below is the main one
        if (address.isBlank()) MainButton(tr("Scan code")) { scanning = true } else SideButton(tr("Scan code"), Modifier.fillMaxWidth()) { scanning = true }
        Notice(if (!desktop) tr("Anyone with this code can spend your money, so never show it to anyone.") else tr("Anyone with this code can spend your money, so never show it to anyone. Your computer has to stay on with Haveno running, or offers go offline and trades do not move on."), Mood.Warn)
        Heading(tr("Or type it in"))
        Entry(address, ::onAddress, tr("Address"), error = problem, keyboard = KeyboardType.Uri, hint = tr("For example abc…xyz.onion"))
        Entry(password, { password = it }, tr("Password"), keyboard = KeyboardType.Password, hint = if (hasPassword) tr("Leave empty to keep the saved one") else null)
        Entry(key, { key = it; keyProblem = null }, tr("Authorization key"), error = keyProblem, keyboard = KeyboardType.Password,
            hint = if (hasKey) tr("Leave empty to keep the saved one") else tr("Only if you were given one"))
        Heading(tr("Connect through"))
        Group {
            for ((own, name, detail) in listOf(Triple(true, tr("Tor in this app"), tr("Nothing else to install")), Triple(false, "Orbot", tr("If you use it anyway, or if your internet provider blocks Tor")))) {
                if (!own) Line()
                Row(Modifier.fillMaxWidth().selectable(ownTor == own, role = Role.RadioButton) { ownTor = own; problem = null; proxyProblem = null }.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(name, style = MaterialTheme.typography.bodyLarge); Small(detail) }
                    if (ownTor == own) Glyph(R.drawable.ic_checkmark, null, tint = palette.accent)
                }
            }
        }
        if (!ownTor) Entry(proxy, { proxy = it; proxyProblem = null }, tr("Tor proxy"), error = proxyProblem, hint = tr("Orbot listens on {0}. Leave empty only for an https address.", Settings.DEFAULT_PROXY))
    }
}

@Composable
private fun ReadyStep(remote: Boolean, onBack: () -> Unit, onStart: () -> Unit) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var allowed by rememberSaveable { mutableStateOf(graph.notifier.allowed) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = graph.notifier.allowed }
    val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    ScrollPage(if (remote) tr("Almost done") else tr("Ready to start"), onBack, bottom = {
        MainButton(if (remote) tr("Connect") else tr("Download and start")) { onStart() }
    }) {
        Panel {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.ic_notifications_outline, null, tint = palette.accent)
                Column(Modifier.weight(1f)) {
                    Text(tr("Notifications"), style = MaterialTheme.typography.titleMedium)
                    Body(tr("Trades have deadlines. Missing one can cost you your deposit."), color = palette.soft)
                }
            }
            if (allowed) Tag(tr("Allowed"), Mood.Good)
            else if (Build.VERSION.SDK_INT >= 33) SideButton(tr("Allow notifications")) { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
        if (!remote) {
            Panel {
                Text(tr("Download"), style = MaterialTheme.typography.titleMedium)
                Body(tr("{0} MB, checked before use. You can leave the app meanwhile; it continues where it stopped if the connection breaks.", remember { graph.backend.installer.downloadBytes } / 1_000_000), color = palette.soft)
                if (metered) Tag(tr("You are on mobile data"), Mood.Warn)
            }
            BatteryPanel()
        } else if (graph.settings.now.ownTor) {
            Notice(tr("While the app is closed it looks for news every 15 minutes or so. Android may delay that. During an open trade, and while an instant crypto offer of yours is online, it stays connected."))
            BatteryPanel(tr("Android can keep the app from staying connected unless you allow it to run in the background."))
        } else Notice(tr("While the app is closed it looks for news every 15 minutes or so. Android may delay that."))
    }
}

@Composable
fun BatteryPanel(why: String = tr("Other traders can only reach you while Haveno runs. Android stops it after a while unless you allow it to run in the background.")) {
    val context = LocalContext.current
    val power = context.getSystemService(android.os.PowerManager::class.java)
    var exempt by rememberSaveable { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { exempt = power.isIgnoringBatteryOptimizations(context.packageName) }
    Panel {
        Text(tr("Stay online"), style = MaterialTheme.typography.titleMedium)
        Body(why, color = palette.soft)
        if (exempt) Tag(tr("Allowed"), Mood.Good)
        else SideButton(tr("Allow in background")) {
            @android.annotation.SuppressLint("BatteryLife")
            val intent = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            open.launch(intent)
        }
    }
}
