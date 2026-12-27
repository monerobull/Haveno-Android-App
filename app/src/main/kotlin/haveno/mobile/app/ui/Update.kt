package haveno.mobile.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.app.R
import haveno.mobile.app.session.Op
import haveno.mobile.core.network.Fees
import haveno.mobile.core.network.Update

fun fees(fees: Fees) = "${percent(fees.maker)} maker, ${percent(fees.taker)} taker"

@Composable
fun UpdateScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val state by graph.updates.state.collectAsStateWithLifecycle()
    val app by graph.hub.settings.state.collectAsStateWithLifecycle()
    val ledger by graph.session.ledgerState.collectAsStateWithLifecycle()
    val busy by graph.busy.collectAsStateWithLifecycle(null)
    val op = operation(UPDATE)
    var asking by remember { mutableStateOf(false) }
    val now = graph.network
    val ready = state.found as? Update.Ready
    ScrollPage("Haveno version", { nav.popBackStack() }, bottom = {
        if (ready != null) MainButton((op as? Op.Running)?.label ?: "Update to ${ready.version}", enabled = busy == null, busy = op is Op.Running) { asking = true }
        else MainButton(if (state.checking) "Checking" else "Check now", busy = state.checking) { graph.updates.check() }
    }) {
        OpNotice(op) { graph.session.operations.clear(UPDATE) }
        if (op !is Op.Running) busy?.let { Notice("$it. You can update when this is done.", Mood.Accent) }
        Panel {
            Fact("Installed", now.release)
            Fact("Network", now.title)
            state.checkedAt?.let { Fact("Last checked", dateTime(it)) }
        }
        state.problem?.let { Notice(it, Mood.Warn, "Could not check for updates") }
        when (val found = state.found) {
            Update.None -> Notice("You have the newest version that works with this app.", Mood.Good)
            is Update.Unchecked -> Notice("${now.name} has released version ${found.version}. It was not yet checked with this app, so the app does not offer it. Your version keeps working until then, unless ${now.name} stops trading for it.", Mood.Accent, "Version ${found.version} is out")
            is Update.NeedsApp -> Notice("${now.name} has released version ${found.version}, but it needs a newer version of this app. You find it on the project page under About.", Mood.Warn, "Update the app first")
            is Update.Ready -> {
                Panel {
                    Text("Version ${found.version}", style = MaterialTheme.typography.titleMedium)
                    Fact("Download", "${found.network.daemon.values.first().bytes / 1_000_000} MB")
                    Fact("Signature", if (found.network.signed != null) "Signed by ${now.name}" else "None")
                    if (found.network.traditional != now.traditional) Fact("New fees", fees(found.network.traditional), valueColor = palette.warn)
                    if (found.network.crypto != now.crypto) Fact("New fees for crypto", fees(found.network.crypto), valueColor = palette.warn)
                }
                if (found.network.signed == null) Notice(unsigned(now.custom), if (now.test) Mood.Plain else Mood.Warn)
                Panel {
                    Text("Make a backup first", style = MaterialTheme.typography.titleMedium)
                    Body("A new version may change your data so that the old one cannot read it any more. There is no way back.", color = palette.soft)
                    SideButton("Make a backup") { nav.navigate("backup") }
                }
                Small("Haveno keeps running during the download. Then it restarts with the new version, which can take a few minutes.")
            }
            null -> {}
        }
        Panel { Toggle("Check once a day", "Asks GitHub for new releases. It sees your internet address, like when Haveno was first loaded.", app.checkUpdates) { graph.hub.settings.setCheckUpdates(it) } }
    }
    if (asking && ready != null) {
        val open = ledger.openTrades()
        Confirm("Update to ${ready.version}?", openTradesText(open) + "Haveno restarts and is offline for a few minutes. You cannot go back to ${now.release} afterwards.", "Update", { asking = false },
            check = if (ready.network.signed == null && now.custom) "I trust this network and the place it is loaded from" else null, danger = open > 0) { graph.install(ready.network) }
    }
}

private fun unsigned(custom: Boolean) = if (custom) "This daemon is not signed, so the app cannot tell whether it really comes from the network. It comes with Monero wallet code, which could be manipulated."
    else "This network does not sign its releases. The download is compared with the checksum GitHub gives."

/** Key of the operation that loads and installs an update. */
const val UPDATE = "update"
