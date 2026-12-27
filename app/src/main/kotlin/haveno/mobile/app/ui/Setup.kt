package haveno.mobile.app.ui

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SetupStep { Welcome, Remote, Wallet, Seed, Backup, Ready }

@Composable
fun Setup() {
    val graph = LocalGraph.current
    var step by rememberSaveable { mutableStateOf(SetupStep.Welcome) }
    var remote by rememberSaveable { mutableStateOf(false) }
    var plan by rememberSaveable { mutableStateOf(Plan.Create) }
    fun back() {
        step = when (step) {
            SetupStep.Remote, SetupStep.Wallet, SetupStep.Welcome -> SetupStep.Welcome
            SetupStep.Seed, SetupStep.Backup -> SetupStep.Wallet
            SetupStep.Ready -> if (remote) SetupStep.Remote else SetupStep.Wallet
        }
    }
    BackHandler(step != SetupStep.Welcome) { back() }
    when (step) {
        SetupStep.Welcome -> Welcome({ remote = false; step = SetupStep.Wallet }, { remote = true; step = SetupStep.Remote })
        SetupStep.Remote -> RemoteForm(graph, "Connect to your node", "Continue", ::back) { step = SetupStep.Ready }
        SetupStep.Wallet -> WalletChoice(::back) { plan = it; step = when (it) { Plan.Seed -> SetupStep.Seed; Plan.Backup -> SetupStep.Backup; else -> SetupStep.Ready } }
        SetupStep.Seed -> SeedForm(graph, "Restore from seed", ::back) { step = SetupStep.Ready }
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
private fun Welcome(onLocal: () -> Unit, onRemote: () -> Unit) = ScrollPage("") {
    // the launcher icon has a wide margin; let it hang out to the left
    Image(painterResource(R.drawable.launcher_foreground), null, Modifier.size(112.dp).offset(x = (-26).dp))
    Text("Trade Monero directly with other people", style = MaterialTheme.typography.headlineMedium)
    Body("Haveno has no company in the middle. Your app talks to other traders over Tor, and both sides lock a deposit until the trade is done.", color = palette.soft)
    Spacer(Modifier.size(4.dp))
    Panel(onClick = onLocal) {
        Text("Run on this phone", style = MaterialTheme.typography.titleMedium)
        Body("Everything stays on your phone. Downloads ${Artifact.downloadBytes / 1_000_000} MB once and needs 1.6 GB of storage. Works best if the phone may keep it running.", color = palette.soft)
        if (!Artifact.supported) Tag("Needs a 64-bit phone", Mood.Warn)
    }
    Panel(onClick = onRemote) {
        Text("Connect to my own node", style = MaterialTheme.typography.titleMedium)
        Body("For people who already run a Haveno node at home or on a server. Light on battery and storage.", color = palette.soft)
    }
}

@Composable
private fun WalletChoice(onBack: () -> Unit, onPick: (Plan) -> Unit) = ScrollPage("Your wallet", onBack) {
    Body("Haveno uses its own Monero wallet to lock deposits and pay out trades.", color = palette.soft)
    Group {
        LinkRow(R.drawable.ic_add, "Create a new wallet", "If you are new to Haveno") { onPick(Plan.Create) }; Line()
        LinkRow(R.drawable.ic_cloud_download_outline, "Restore a backup file", "Brings back trades, payment accounts and the wallet. Also works with backups from the older Haveno app") { onPick(Plan.Backup) }; Line()
        LinkRow(R.drawable.ic_key_outline, "Restore from seed words", "Brings back the money only, not trades or accounts") { onPick(Plan.Seed) }
    }
}

@Composable
fun SeedForm(graph: Graph, title: String, onBack: () -> Unit, onDone: () -> Unit) {
    Secret()
    var words by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    val list = words.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val parsed = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
    val dateError = if (date.isBlank() || parsed != null && parsed <= LocalDate.now()) null else "Write it as 2025-03-31"
    ScrollPage(title, onBack, bottom = {
        MainButton("Continue", enabled = list.size == 25 && dateError == null) {
            graph.settings.pendingSeed = list.joinToString(" ") + "|" + (parsed?.toString() ?: "")
            onDone()
        }
    }) {
        Body("Enter the 25 words of a Haveno or Monero wallet, in order.", color = palette.soft)
        Entry(words, { words = it }, "Seed words", lines = 4, hint = "${list.size} of 25 words", keyboard = KeyboardType.Password)
        Entry(date, { date = it }, "Wallet created on (optional)", hint = "Year-month-day. Without it the whole blockchain is searched, which takes hours.", error = dateError)
        Notice("Funds locked in open trades cannot be brought back with the seed. If you have a backup file, use that instead.", Mood.Warn)
    }
}

@Composable
private fun BackupChoice(graph: Graph, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf<String?>(null) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var password by rememberSaveable { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            problem = copyBackup(context, uri, graph.session)
            name = if (problem == null) "Backup file ready (${graph.session.backupToRestore.length() / 1_000_000} MB)" else null
        }
    }
    Secret()
    ScrollPage("Restore a backup", onBack, bottom = {
        MainButton("Continue", enabled = name != null) {
            // stored for the local account; the mode is set in the last step
            BackupPassword.value = password.ifEmpty { Session.LEGACY_PASSWORD }
            onDone()
        }
    }) {
        Body("Choose the backup file you saved from Haveno.", color = palette.soft)
        SideButton(if (name == null) "Choose file" else "Choose another file") { pick.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }
        name?.let { Notice(it, Mood.Good) }
        problem?.let { Notice(it, Mood.Bad) }
        Entry(password, { password = it }, "Account password", hint = "Leave empty for backups from the older Haveno app.", keyboard = KeyboardType.Password)
        Notice("Do not keep using the same account in another app or on another device. Two copies running at once can break open trades.", Mood.Warn)
    }
}

/** Handed over to the settings once the mode is known, because passwords are kept per mode. */
object BackupPassword { @Volatile var value: String? = null }

private suspend fun copyBackup(context: Context, uri: Uri, session: Session): String? = withContext(Dispatchers.IO) {
    try {
        val target = session.backupToRestore
        context.contentResolver.openInputStream(uri)!!.use { input -> target.outputStream().use { input.copyTo(it) } }
        val magic = target.inputStream().use { input -> ByteArray(2).also { input.read(it) } }
        if (magic.decodeToString() == "PK") null else { target.delete(); "That is not a Haveno backup. It should be a .zip file." }
    } catch (e: Exception) {
        "The file could not be read: ${e.message}"
    }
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
                ?: "Write the proxy as host:port".takeIf { proxy.isNotBlank() && Session.proxyAddress(proxy) == null }
            if (problem == null) {
                if (password.isNotEmpty()) graph.settings.remotePassword = password
                graph.settings.update { copy(remoteUrl = url.getOrThrow().toString(), proxy = proxy.trim()) }
                onDone()
            }
        }
    }) {
        Body("Your node shows its address and password when it starts. You can paste both at once.", color = palette.soft)
        Entry(address, ::onAddress, "Address", error = problem, keyboard = KeyboardType.Uri, hint = "For example abc…xyz.onion")
        Entry(password, { password = it }, "Password", keyboard = KeyboardType.Password, hint = if (hasPassword) "Leave empty to keep the saved one" else null)
        Entry(proxy, { proxy = it }, "Tor proxy", hint = "Orbot listens on ${Settings.DEFAULT_PROXY}. Leave empty only for an https address.")
        Notice("To reach an .onion address, install Orbot and turn it on first.", Mood.Plain)
    }
}

@Composable
private fun ReadyStep(remote: Boolean, onBack: () -> Unit, onStart: () -> Unit) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var allowed by rememberSaveable { mutableStateOf(graph.notifier.allowed) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = graph.notifier.allowed }
    val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    ScrollPage(if (remote) "Almost done" else "Ready to start", onBack, bottom = {
        MainButton(if (remote) "Connect" else "Download and start") { onStart() }
    }) {
        Panel {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.ic_notifications_outline, null, tint = palette.accent)
                Column(Modifier.weight(1f)) {
                    Text("Notifications", style = MaterialTheme.typography.titleMedium)
                    Body("Trades have deadlines. Missing one can cost you your deposit.", color = palette.soft)
                }
            }
            if (allowed) Tag("Allowed", Mood.Good)
            else if (Build.VERSION.SDK_INT >= 33) SideButton("Allow notifications") { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
        if (!remote) {
            Panel {
                Text("Download", style = MaterialTheme.typography.titleMedium)
                Body("${Artifact.downloadBytes / 1_000_000} MB, checked before use. You can leave the app meanwhile; it continues where it stopped if the connection breaks.", color = palette.soft)
                if (metered) Tag("You are on mobile data", Mood.Warn)
            }
            BatteryPanel()
        } else Notice("While the app is closed it looks for news every 15 minutes or so. Android may delay that.")
    }
}

@Composable
fun BatteryPanel() {
    val context = LocalContext.current
    val power = context.getSystemService(android.os.PowerManager::class.java)
    var exempt by rememberSaveable { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { exempt = power.isIgnoringBatteryOptimizations(context.packageName) }
    Panel {
        Text("Stay online", style = MaterialTheme.typography.titleMedium)
        Body("Other traders can only reach you while Haveno runs. Android stops it after a while unless you allow it to run in the background.", color = palette.soft)
        if (exempt) Tag("Allowed", Mood.Good)
        else SideButton("Allow in background") {
            @android.annotation.SuppressLint("BatteryLife")
            val intent = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            open.launch(intent)
        }
    }
}
