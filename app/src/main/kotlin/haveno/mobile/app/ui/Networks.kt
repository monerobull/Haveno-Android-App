package haveno.mobile.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.app.BuildConfig
import haveno.mobile.app.Hub
import haveno.mobile.app.R
import haveno.mobile.app.data.Language
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Tongue
import haveno.mobile.app.runtime.Artifact
import haveno.mobile.core.network.BadLink
import haveno.mobile.core.network.DaemonRelease
import haveno.mobile.core.network.Network
import haveno.mobile.core.network.SignedHashes
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Bucket
import haveno.mobile.core.trade.LedgerState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

val NOT_AFFILIATED: String get() = tr("This app is not affiliated with any Haveno network.")

/** The picture of a network and the background it is made for. Null if the app has none. */
private fun logo(network: Network): Pair<Int, Color>? = when (network.id) {
    "agoraswap" -> R.drawable.network_agoraswap to Color.Black
    "retoswap" -> R.drawable.network_retoswap to Color.Black
    "haveno" -> R.drawable.network_haveno to Color.White
    else -> null
}

@Composable
fun Logo(network: Network, size: Dp = 48.dp) {
    val picture = logo(network)
    // the name is always next to it, so there is nothing to read out
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 4)).background(picture?.second ?: palette.accentWash).clearAndSetSemantics { }, Alignment.Center) {
        if (picture != null) Image(painterResource(picture.first), null, Modifier.size(size * 0.84f))
        else Text(network.name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge, color = palette.accent)
    }
}

/** The first page of the app, until a network is picked. */
@Composable
fun PickNetwork(hub: Hub) {
    var form by rememberSaveable { mutableStateOf<String?>(null) }
    form?.let { NetworkForm(hub, it) { form = null }; return }
    ListPage("", actions = { LanguageChip(hub) }) {
        item { Text(tr("Pick a Haveno network"), style = MaterialTheme.typography.headlineMedium) }
        item { Body(tr("Each network has its own traders, fees and arbitrators, and gets its own Monero wallet on this phone. You can change it later under More."), color = palette.soft) }
        item { NetworkList(hub, null, true, { form = it }) { hub.choose(it) } }
        item { Notice(NOT_AFFILIATED) }
    }
}

/** Also for someone who cannot read the page around it: the picture and the name of the language say what it is. */
@Composable
private fun LanguageChip(hub: Hub) {
    var picking by remember { mutableStateOf(false) }
    Row(Modifier.padding(end = 16.dp).clip(CircleShape).background(palette.surface).clickable(onClickLabel = tr("Language")) { picking = true }.heightIn(min = 40.dp).padding(horizontal = 14.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Glyph(R.drawable.ic_language_outline, null, size = 18.dp)
        Text(Tongue.now.title, style = MaterialTheme.typography.bodyMedium)
        Glyph(R.drawable.ic_chevron_down, null, tint = palette.soft, size = 14.dp)
    }
    if (picking) LanguagePicker(hub) { picking = false }
}

@Composable
fun LanguagePicker(hub: Hub, onDismiss: () -> Unit) =
    Picker(tr("Language"), Language.entries.map { Option(it, it.title) }, Tongue.now, onDismiss) { hub.settings.setLanguage(it) }

/** The same list in the settings. */
@Composable
fun NetworkScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val hub = graph.hub
    val busy by graph.busy.collectAsStateWithLifecycle(null)
    val ledger by graph.session.ledgerState.collectAsStateWithLifecycle()
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    var form by rememberSaveable { mutableStateOf<String?>(null) }
    var next by remember { mutableStateOf<Network?>(null) }
    form?.let { NetworkForm(hub, it) { form = null }; return }
    ListPage(tr("Network"), { nav.popBackStack() }) {
        item { Body(tr("The app is with one network at a time. Each has its own Monero wallet, trades, payment accounts and settings, and they stay on this phone when you switch."), color = palette.soft) }
        busy?.let { item { Notice(tr("{0}. You can switch when this is done.", it), Mood.Accent) } }
        item { NetworkList(hub, graph.network, busy == null, { form = it }) { next = it } }
        item { Notice(NOT_AFFILIATED) }
    }
    next?.let { network ->
        val open = ledger.openTrades()
        Confirm(tr("Switch to {0}?", network.title), openTradesText(open) + if (prefs.mode == Mode.Local)
            tr("The app first saves everything, which can take a minute or two. After that {0} is offline until you switch back: your offers there cannot be taken, and trades there do not move on while their deadlines keep running.", graph.network.title)
            else if (prefs.desktop) tr("The app no longer looks for news from {0} on your computer until you switch back.", graph.network.title)
            else tr("The app no longer looks for news from your {0} node until you switch back.", graph.network.title),
            tr("Switch"), { next = null }, danger = open > 0) { hub.choose(network) }
    }
}

fun LedgerState.openTrades() = trades.values.count { it.bucket == Bucket.Open && it.missingSince == null && !it.view.finished }
fun openTradesText(open: Int) = when (open) { 0 -> ""; 1 -> tr("You have 1 open trade. "); else -> tr("You have {0} open trades. ", open) }

/** Shown while the node of the old network saves its data. */
@Composable
fun LeavingNetwork(network: Network) = Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    Logo(network, 64.dp)
    Text(tr("Leaving {0}", network.name), style = MaterialTheme.typography.titleLarge)
    Text(tr("Saving your data. This can take a minute or two; please leave the app open."), style = MaterialTheme.typography.bodyMedium, color = palette.soft, textAlign = TextAlign.Center)
    Progress(null)
}

/** [onForm] gets the id of the network to change, or an empty text for a new one. */
@Composable
private fun NetworkList(hub: Hub, current: Network?, enabled: Boolean, onForm: (String) -> Unit, onPick: (Network) -> Unit) {
    val state by hub.settings.state.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf<Network?>(null) }
    var removing by remember { mutableStateOf<Network?>(null) }
    Group {
        state.networks.forEach { network ->
            val here = network.id == current?.id
            Row(Modifier.fillMaxWidth().clickable(enabled = enabled && !here) { onPick(network) }.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Logo(network)
                Column(Modifier.weight(1f)) {
                    Text(network.title, style = MaterialTheme.typography.titleMedium)
                    Small(if (network.custom) network.link!!.substringAfter("://") else if (network.test) tr("Test money without value, for trying things out") else tr("Real Monero"))
                }
                if (here) Tag(tr("In use"), Mood.Good, Modifier.padding(end = 8.dp))
                if (network.custom) IconAction(R.drawable.ic_ellipsis_vertical, tr("Options for {0}", network.name), palette.soft) { menu = network }
                else if (!here) Glyph(R.drawable.ic_chevron_forward, null, Modifier.padding(end = 8.dp), palette.soft, 16.dp)
            }
            Line()
        }
        LinkRow(R.drawable.ic_add, tr("Add a custom network"), tr("With the link to its Haveno daemon")) { onForm("") }
    }
    menu?.let { network ->
        Picker(network.title, listOfNotNull(
            Option("link", tr("Change the daemon link"), tr("For example for a new version. The wallet stays")).takeIf { enabled },
            Option("remove", tr("Remove"), if (network.id == current?.id) tr("Switch to another network first") else null)), null, { menu = null }) {
            if (it == "link") onForm(network.id) else if (network.id != current?.id) removing = network
        }
    }
    removing?.let { network ->
        val used = remember(network) { hub.isUsed(network) }
        Confirm(tr("Remove {0}?", network.name), if (used) tr("This deletes its wallet, trades and payment accounts from this phone. Without a backup or the seed words, any Monero in that wallet is lost.") else tr("You can add it again with its link."),
            if (used) tr("Delete everything") else tr("Remove"), { removing = null }, check = tr("I have a backup, or there is nothing in the wallet").takeIf { used }, danger = true) { hub.remove(network) }
    }
}

/** Adds a network by the link to its daemon, or gives the custom network [id] another daemon. */
@Composable
private fun NetworkForm(hub: Hub, id: String, onClose: () -> Unit) {
    val old = remember(id) { hub.settings.now.custom.firstOrNull { it.id == id } }
    val scope = rememberCoroutineScope()
    var link by rememberSaveable { mutableStateOf(old?.link.orEmpty()) }
    var name by rememberSaveable { mutableStateOf(old?.name.orEmpty()) }
    var key by rememberSaveable { mutableStateOf(old?.key.orEmpty()) }
    val fingerprint = remember(key) { SignedHashes.fingerprint(key) }
    var found by remember { mutableStateOf<Network?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    fun check() {
        problem = null
        job = scope.launch {
            try {
                val network = hub.releases.look(link, old?.id ?: "custom-${UUID.randomUUID().toString().take(8)}", key.trim().ifEmpty { null })
                val same = hub.settings.now.networks.firstOrNull { it.id != old?.id && it.daemon[Artifact.abi]?.url == network.daemon[Artifact.abi]?.url }
                problem = when {
                    same != null -> tr("This is {0}, which is already in the list.", same.title)
                    // another folder or kind of money would hide the wallet
                    old != null && (network.dataName != old.dataName || network.test != old.test) -> tr("This daemon is for another network. Add it as a new one instead.")
                    old != null && network.isOlderThan(old) -> tr("This is version {0}, older than your {1}. It might not be able to read your data.", network.release, old.release)
                    else -> null
                }
                if (problem == null) { found = network; if (name.isBlank()) name = network.name }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = if (e is BadLink) e.message else tr("The link could not be checked: {0}", e.message ?: tr("no answer"))
            }
            job = null
        }
    }
    BackHandler(onBack = onClose)
    val network = found
    val taken = hub.settings.now.networks.any { it.id != old?.id && it.name.equals(name.trim(), true) && it.test == network?.test }
    ScrollPage(if (old == null) tr("Add a network") else tr("Change the daemon"), onClose, bottom = {
        // down here it is seen however far the page is scrolled
        problem?.let { Notice(it, Mood.Bad) }
        if (network == null) MainButton(if (job != null) tr("Checking") else tr("Check link"), enabled = link.isNotBlank() && (key.isBlank() || fingerprint != null), busy = job != null) { check() }
        else MainButton(if (old == null) tr("Add network") else tr("Save"), enabled = name.isNotBlank() && !taken) {
            val new = network.copy(name = name.trim())
            if (old == null) hub.settings.put(new) else hub.change(new)
            onClose()
        }
    }) {
        Body(tr("Enter the link to the Haveno daemon of the network. That is usually the release page on GitHub, or a folder on a web server with the file {0}.", DaemonRelease.JARS[Artifact.abi] ?: "daemon-linux-aarch64.jar"), color = palette.soft)
        Entry(link, { link = it; found = null; problem = null }, tr("Daemon link"), keyboard = KeyboardType.Uri, hint = tr("For example https://github.com/name/haveno/releases/tag/v{0}", BuildConfig.DAEMON_SUPPORTED), enabled = job == null)
        Entry(key, { key = it; found = null; problem = null }, tr("Public key of the network (optional)"), lines = 2, most = 4, enabled = job == null,
            error = tr("This is not a public key").takeIf { key.isNotBlank() && fingerprint == null },
            hint = tr("If the network signs its releases. The app then only accepts daemons and updates signed with it."))
        if (fingerprint != null) Panel { Text(tr("Compare this fingerprint with the one on the website of the network"), style = MaterialTheme.typography.bodyMedium, color = palette.soft); Text(fingerprint, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace) }
        Notice(tr("The daemon comes with Monero wallet code, which could be manipulated. Only add networks you trust."), Mood.Warn)
        if (network != null) {
            Entry(name, { name = it.filterNot(Char::isISOControl).take(40) }, tr("Name"), error = tr("There is a network with this name").takeIf { taken })
            Panel {
                Fact(tr("Network"), if (network.test) tr("Testnet (test money)") else tr("Mainnet (real Monero)"))
                Fact(tr("Haveno"), network.release)
                Fact(tr("Signature"), if (network.signed != null) tr("Good") else tr("Not checked"))
                Fact(tr("Fees"), fees(network.traditional))
                Fact(tr("Fees for crypto"), fees(network.crypto))
                Fact(tr("Download"), "${network.daemon.values.first().bytes / 1_000_000} MB")
            }
        }
    }
}
