package haveno.mobile.app.runtime

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import haveno.mobile.app.HavenoApplication
import haveno.mobile.app.MainActivity
import haveno.mobile.app.Place
import haveno.mobile.app.R
import haveno.mobile.app.data.Mode
import haveno.mobile.app.session.Link
import haveno.mobile.app.session.Notifier
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Bucket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
/** Keeps the process, and with it the local node, alive while the app is not on screen. */
class BackendService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        val hub = (application as HavenoApplication).hub
        show(tr("Starting"), quiet = true)
        // while the app leaves a network, its node is still there and needs us until it has saved everything
        if ((hub.place.value as? Place.With)?.graph?.settings?.now?.mode != Mode.Local) { stopSelf(); return }
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "haveno:node").apply { setReferenceCounted(false) }

        scope.launch {
            hub.place.filterIsInstance<Place.With>().map { it.graph }.distinctUntilChanged().flatMapLatest { graph -> combine(graph.session.link, graph.session.ledgerState, graph.session.activeOffers, hub.settings.state.map { it.language }.distinctUntilChanged()) { link, ledger, offers, _ ->
                val trades = ledger.trades.values.count { it.bucket == Bucket.Open && it.missingSince == null && !it.view.finished }
                val busy = listOfNotNull(
                    (if (trades == 1) tr("1 open trade") else tr("{0} open trades", trades)).takeIf { trades > 0 },
                    (if (offers == 1) tr("1 active offer") else tr("{0} active offers", offers)).takeIf { offers > 0 },
                ).joinToString(", ")
                val text = if (link is Link.Ready) busy.ifEmpty { tr("Running") } else link.title
                // the peer and the arbitrator need answers from us; with nothing going on the phone may sleep
                text to (link !is Link.Ready || trades > 0 || offers > 0)
            } }.distinctUntilChanged().collectLatest { (text, awake) ->
                show(text, quiet = true)
                if (!awake) wakeLock?.release()
                // renewed in time, because a trade can go on for days without any change here
                while (awake) { wakeLock?.acquire(WAKE_LIMIT_MS); delay(WAKE_LIMIT_MS / 2) }
            }
        }
    }

    // sticky: if Android needed the memory, it starts us again when it can
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = (application as HavenoApplication).hub.graph ?: return START_STICKY // the next network says whether it needs us
        if (graph.settings.now.mode != Mode.Local) return START_NOT_STICKY
        graph.scope.launch { graph.backend.start() }
        return START_STICKY
    }

    private fun show(text: String, quiet: Boolean) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, Notifier.SERVICE)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(getString(R.string.app_name)).setContentText(text)
            .setContentIntent(open).setOngoing(true).setSilent(quiet).setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.release()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val WAKE_LIMIT_MS = 2L * 3_600_000

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, BackendService::class.java))
        fun stop(context: Context) = context.stopService(Intent(context, BackendService::class.java))
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = (context.applicationContext as HavenoApplication).hub.graph?.settings?.now ?: return
        if (prefs.mode == Mode.Local && prefs.keepRunning) runCatching { BackendService.start(context) }
    }
}
