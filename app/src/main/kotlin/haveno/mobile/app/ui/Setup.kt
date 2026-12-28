package haveno.mobile.app.ui

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import haveno.mobile.app.Graph
import haveno.mobile.app.R
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Plan
import haveno.mobile.app.data.Settings
import haveno.mobile.app.runtime.Artifact
import haveno.mobile.app.session.Session
import haveno.mobile.core.client.Endpoint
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

private enum class SetupStep { Welcome, Remote, Wallet, Seed, Backup, Ready }

@Composable
fun Setup() {
    val graph = LocalGraph.current
    var step by rememberSaveable { mutableStateOf(if (KeptBackup.isFor(graph)) SetupStep.Backup else SetupStep.Welcome) }
    var remote by rememberSaveable { mutableStateOf(false) }
    var plan by rememberSaveable { mutableStateOf(if (KeptBackup.isFor(graph)) Plan.Backup else Plan.Create) }
    fun back() {
        step = when (step) {
            SetupStep.Remote, SetupStep.Wallet, SetupStep.Welcome -> SetupStep.Welcome
            SetupStep.Seed, SetupStep.Backup -> SetupStep.Wallet
            SetupStep.Ready -> if (remote) SetupStep.Remote else SetupStep.Wallet
        }
    }
    BackHandler { if (step == SetupStep.Welcome) graph.hub.choose(null) else back() }
    when (step) {
        SetupStep.Welcome -> Welcome({ graph.hub.choose(null) }, { remote = false; step = SetupStep.Wallet }, { remote = true; step = SetupStep.Remote })
        SetupStep.Remote -> RemoteForm(graph, tr("Connect to your node"), tr("Continue"), ::back) { step = SetupStep.Ready }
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
private fun Welcome(onBack: () -> Unit, onLocal: () -> Unit, onRemote: () -> Unit) = ScrollPage(LocalGraph.current.network.title, onBack) {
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
    Panel(onClick = onRemote) {
        Text(tr("Connect to my own node"), style = MaterialTheme.typography.titleMedium)
        Body(tr("For people who already run a Haveno node at home or on a server. Light on battery and storage."), color = palette.soft)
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

@Composable
fun RemoteForm(graph: Graph, title: String, action: String, onBack: () -> Unit, onDone: () -> Unit) {
    var address by rememberSaveable { mutableStateOf(graph.settings.now.remoteUrl) }
    var password by rememberSaveable { mutableStateOf("") }
    var proxy by rememberSaveable { mutableStateOf(graph.settings.now.proxy) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val hasPassword = graph.settings.remotePassword != null
    fun onAddress(text: String) {
        problem = null
        // the node prints "address;password" for pasting in one go
        if (';' in text) { address = text.substringBefore(';').trim(); password = text.substringAfter(';').trim() } else address = text
    }
    ScrollPage(title, onBack, bottom = {
        MainButton(action, enabled = address.isNotBlank() && (password.isNotEmpty() || hasPassword)) {
            val url = Endpoint.parseRemoteUrl(address)
            problem = url.exceptionOrNull()?.message
                ?: tr("Write the proxy as host:port").takeIf { proxy.isNotBlank() && Session.proxyAddress(proxy) == null }
            if (problem == null) {
                if (password.isNotEmpty()) graph.settings.remotePassword = password
                graph.settings.update { copy(remoteUrl = url.getOrThrow().toString(), proxy = proxy.trim()) }
                onDone()
            }
        }
    }) {
        Body(tr("Your node shows its address and password when it starts. You can paste both at once."), color = palette.soft)
        Entry(address, ::onAddress, tr("Address"), error = problem, keyboard = KeyboardType.Uri, hint = tr("For example abc…xyz.onion"))
        Entry(password, { password = it }, tr("Password"), keyboard = KeyboardType.Password, hint = if (hasPassword) tr("Leave empty to keep the saved one") else null)
        Entry(proxy, { proxy = it }, tr("Tor proxy"), hint = tr("Orbot listens on {0}. Leave empty only for an https address.", Settings.DEFAULT_PROXY))
        Notice(tr("To reach an .onion address, install Orbot and turn it on first."), Mood.Plain)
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
        } else Notice(tr("While the app is closed it looks for news every 15 minutes or so. Android may delay that."))
    }
}

@Composable
fun BatteryPanel() {
    val context = LocalContext.current
    val power = context.getSystemService(android.os.PowerManager::class.java)
    var exempt by rememberSaveable { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { exempt = power.isIgnoringBatteryOptimizations(context.packageName) }
    Panel {
        Text(tr("Stay online"), style = MaterialTheme.typography.titleMedium)
        Body(tr("Other traders can only reach you while Haveno runs. Android stops it after a while unless you allow it to run in the background."), color = palette.soft)
        if (exempt) Tag(tr("Allowed"), Mood.Good)
        else SideButton(tr("Allow in background")) {
            @android.annotation.SuppressLint("BatteryLife")
            val intent = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            open.launch(intent)
        }
    }
}
