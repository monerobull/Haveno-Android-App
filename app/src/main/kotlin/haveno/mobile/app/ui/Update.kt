package haveno.mobile.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.app.BuildConfig
import haveno.mobile.app.R
import haveno.mobile.app.session.Op
import haveno.mobile.app.session.StrangeNode
import haveno.mobile.core.network.Approvals
import haveno.mobile.core.network.Fees
import haveno.mobile.core.network.Update
import haveno.mobile.core.text.tr

fun fees(fees: Fees) = tr("{0} maker, {1} taker", percent(fees.maker), percent(fees.taker))

@Composable
fun UpdateScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val state by graph.updates.state.collectAsStateWithLifecycle()
    val app by graph.hub.settings.state.collectAsStateWithLifecycle()
    val ledger by graph.session.ledgerState.collectAsStateWithLifecycle()
    val busy by graph.busy.collectAsStateWithLifecycle(null)
    val appCheck by graph.appUpdates.state.collectAsStateWithLifecycle()
    val checking = state.checking || appCheck.checking
    val newApp by graph.appUpdates.found.collectAsStateWithLifecycle(null)
    val op = operation(UPDATE)
    var asking by remember { mutableStateOf(false) }
    val now = graph.network
    val ready = state.found as? Update.Ready
    ScrollPage(tr("Haveno version"), { nav.popBackStack() }, bottom = {
        if (ready != null) MainButton((op as? Op.Running)?.label ?: tr("Update to {0}", ready.version), enabled = busy == null, busy = op is Op.Running) { asking = true }
        else MainButton(if (checking) tr("Checking") else tr("Check now"), busy = checking) { graph.updates.check(); graph.appUpdates.check() }
    }) {
        OpNotice(op) { graph.session.operations.clear(UPDATE) }
        newApp?.let { AppUpdateNotice(it, local = true) }
        if (op !is Op.Running) busy?.let { Notice(tr("{0}. You can update when this is done.", it), Mood.Accent) }
        Panel {
            Fact(tr("Haveno"), now.release)
            Fact(tr("App"), BuildConfig.VERSION_NAME)
            Fact(tr("Network"), now.title)
            state.checkedAt?.let { Fact(tr("Last checked"), dateTime(it)) }
        }
        state.problem?.let { Notice(it, Mood.Warn, tr("Could not check for updates")) }
        // without a connection both fail for the same reason
        appCheck.problem?.takeIf { it != state.problem }?.let { Notice(it, Mood.Warn, tr("Could not check for a new version of the app")) }
        when (val found = state.found) {
            Update.None -> if (appCheck.done && newApp == null) Notice(tr("Haveno and this app are up to date."), Mood.Good) else Notice(tr("You have the newest Haveno that works with this app."), Mood.Good)
            is Update.Unchecked -> Notice(tr("{0} has released version {1}. It was not yet checked with this app, so the app does not offer it. Your version keeps working until then, unless {0} stops trading for it.", now.name, found.version), Mood.Accent, tr("Version {0} is out", found.version))
            is Update.NeedsApp -> Notice(tr("{0} has released version {1}, but it needs a newer version of this app. You find it on the project page under About.", now.name, found.version), Mood.Warn, tr("Update the app first"))
            is Update.Ready -> {
                Panel {
                    Text(tr("Version {0}", found.version), style = MaterialTheme.typography.titleMedium)
                    Fact(tr("Download"), "${found.network.daemon.values.first().bytes / 1_000_000} MB")
                    Fact(tr("Signature"), if (found.network.signed != null) tr("Signed by {0}", now.name) else tr("None"))
                    if (found.network.traditional != now.traditional) Fact(tr("New fees"), fees(found.network.traditional), valueColor = palette.warn)
                    if (found.network.crypto != now.crypto) Fact(tr("New fees for crypto"), fees(found.network.crypto), valueColor = palette.warn)
                }
                if (found.network.signed == null) Notice(unsigned(now.custom), if (now.test) Mood.Plain else Mood.Warn)
                Panel {
                    Text(tr("Make a backup first"), style = MaterialTheme.typography.titleMedium)
                    Body(tr("A new version may change your data so that the old one cannot read it any more. There is no way back."), color = palette.soft)
                    SideButton(tr("Make a backup")) { nav.navigate("backup") }
                }
                Small(tr("Haveno keeps running during the download. Then it restarts with the new version, which can take a few minutes."))
            }
            null -> {}
        }
        Panel { Toggle(tr("Check once a day"), tr("Asks GitHub for new releases of Haveno and of this app. It sees your internet address, like when Haveno was first loaded."), app.checkUpdates) { graph.hub.settings.setCheckUpdates(it) } }
    }
    if (asking && ready != null) {
        val open = ledger.openTrades()
        Confirm(tr("Update to {0}?", ready.version), openTradesText(open) + tr("Haveno restarts and is offline for a few minutes. You cannot go back to {0} afterwards.", now.release), tr("Update"), { asking = false },
            check = if (ready.network.signed == null && now.custom) tr("I trust this network and the place it is loaded from") else null, danger = open > 0) { graph.install(ready.network) }
    }
}

/** The app does not update itself, so this only tells where the new one is. */
@Composable
fun AppUpdateNotice(version: String, local: Boolean) {
    val context = LocalContext.current
    Notice(tr("You have {0}. Download the new version and install it over this one. Your wallet and trades stay.", BuildConfig.VERSION_NAME) + if (local) tr(" Stop Haveno first, under More, Connection.") else "",
        Mood.Accent, tr("Version {0} of this app is out", version), tr("Open the download page")) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.APP_LINK.trimEnd('/') + "/releases/latest"))) }
    }
}

fun strangeNodeTitle(node: StrangeNode, desktop: Boolean) = if (!desktop) tr("Your node runs Haveno {0}", node.version) else tr("Your computer runs Haveno {0}", node.version)

fun strangeNodeText(node: StrangeNode, desktop: Boolean) = when (node.verdict) {
    Approvals.Verdict.NeedsApp -> tr("This app was made for Haveno {0}, and Haveno {1} needs a newer version of it. Until you update the app, some things may fail or be shown wrongly, also in trades.", BuildConfig.DAEMON_SUPPORTED, node.version)
    Approvals.Verdict.Blocked -> if (!desktop) tr("This app was made for Haveno {0}, and Haveno {1} is known to cause problems with it. Use another version on your node before you trade.", BuildConfig.DAEMON_SUPPORTED, node.version)
        else tr("This app was made for Haveno {0}, and Haveno {1} is known to cause problems with it. Use another version on your computer before you trade.", BuildConfig.DAEMON_SUPPORTED, node.version)
    else -> if (!desktop) tr("This app was made for Haveno {0}. Nobody has checked yet whether it works with Haveno {1}. Some things may fail or be shown wrongly, also in trades. Look for an update of the app or of your node.", BuildConfig.DAEMON_SUPPORTED, node.version)
        else tr("This app was made for Haveno {0}. Nobody has checked yet whether it works with Haveno {1}. Some things may fail or be shown wrongly, also in trades. Look for an update of the app or of Haveno on your computer.", BuildConfig.DAEMON_SUPPORTED, node.version)
}

private fun unsigned(custom: Boolean) = if (custom) tr("This daemon is not signed, so the app cannot tell whether it really comes from the network. It comes with Monero wallet code, which could be manipulated.")
    else tr("This network does not sign its releases. The download is compared with the checksum GitHub gives.")

/** Key of the operation that loads and installs an update. */
const val UPDATE = "update"
