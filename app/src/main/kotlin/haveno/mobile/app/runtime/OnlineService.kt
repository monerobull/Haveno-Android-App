package haveno.mobile.app.runtime

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.content.ContextCompat
import haveno.mobile.app.Graph
import haveno.mobile.app.HavenoApplication
import haveno.mobile.app.Place
import haveno.mobile.app.session.Link
import haveno.mobile.app.session.Notifier
import haveno.mobile.app.session.isActive
import haveno.mobile.app.ui.openTrades
import haveno.mobile.core.text.tr
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the app and its Tor connected to Haveno on another computer while a trade is open or an instant offer waits for a taker, or always if the user
 * wants that. It ends by itself when none of it is the case any more: stopping it from outside before it has shown its notification would crash the app.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnlineService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val hub get() = (application as HavenoApplication).hub
    private var text = tr("Connecting")

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        show()
        scope.launch {
            hub.place.flatMapLatest { place -> (place as? Place.At)?.graph?.let(::wanted) ?: flowOf(null) }.distinctUntilChanged().collectLatest { new ->
                if (new == null) { stopSelf(); return@collectLatest }
                text = new; show()
            }
        }
        scope.launch {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "haveno:online").apply { setReferenceCounted(false) }
            try {
                hub.place.flatMapLatest { (it as? Place.At)?.graph?.session?.link ?: flowOf(Link.Off) }.map { it == Link.Ready }.distinctUntilChanged().collectLatest { ready ->
                    // if the computer is off, the phone may sleep after a while; the periodic check still tries
                    if (!ready) { lock.acquire(PATIENCE.inWholeMilliseconds); return@collectLatest }
                    while (true) { lock.acquire(WAKE_LIMIT.inWholeMilliseconds); delay(WAKE_LIMIT / 2) }
                }
            } finally { lock.release() }
        }
    }

    /** What to say, or null if nothing needs the connection. */
    private fun wanted(graph: Graph): Flow<String?> = combine(graph.session.stays, graph.session.link, graph.session.ledgerState, graph.hub.settings.state.map { it.language }.distinctUntilChanged()) { stays, link, ledger, _ ->
        when {
            !stays -> null
            link == Link.Ready -> busyText(ledger.openTrades(), ledger.offers.values.count { it.isActive }).ifEmpty { link.title }
            link == Link.Off -> tr("Connecting") // nothing is stopped, the app has only just begun
            else -> link.title
        }
    }

    // sticky: if Android needed the memory, it starts us again when it can
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        show()
        return if (hub.graph?.session?.stays?.value == true) START_STICKY else { stopSelf(); START_NOT_STICKY }
    }

    private fun show() = showForeground(NOTIFICATION_ID, Notifier.ONLINE, text)

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 2
        private val WAKE_LIMIT = 120.minutes
        private val PATIENCE = 10.minutes

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, OnlineService::class.java))
    }
}
