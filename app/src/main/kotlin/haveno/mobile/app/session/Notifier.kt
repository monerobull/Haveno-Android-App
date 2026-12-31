package haveno.mobile.app.session

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import haveno.mobile.app.MainActivity
import haveno.mobile.app.R
import haveno.mobile.app.ui.lostOffersText
import haveno.mobile.app.ui.lostOffersTitle
import haveno.mobile.app.ui.passwordLostText
import haveno.mobile.app.ui.passwordLostTitle
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.ChatKind
import haveno.mobile.core.trade.LedgerState
import haveno.mobile.core.trade.TradeEvent

/** Turns trade events into notifications that open the right screen. */
class Notifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** The route on screen while the app is open; nothing is announced that the user is looking at. */
    @Volatile var visibleRoute: String? = null

    init { nameChannels() }

    /** Creates them, or gives them their names in another language. */
    fun nameChannels() {
        manager.createNotificationChannels(listOf(
            NotificationChannel(TRADES, tr("Trades"), NotificationManager.IMPORTANCE_HIGH).apply { description = tr("When a trade needs you or makes progress") },
            NotificationChannel(MESSAGES, tr("Messages"), NotificationManager.IMPORTANCE_HIGH).apply { description = tr("From traders and arbitrators") },
            NotificationChannel(SERVICE, tr("Node running"), NotificationManager.IMPORTANCE_LOW).apply { description = tr("Shown while your Haveno node runs on this phone"); setShowBadge(false) },
            NotificationChannel(ONLINE, tr("Staying connected"), NotificationManager.IMPORTANCE_LOW).apply { description = tr("Shown while the app stays connected to Haveno on your computer"); setShowBadge(false) },
        ))
    }

    val allowed: Boolean get() = manager.areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    fun show(events: List<TradeEvent>, state: LedgerState) {
        if (!allowed) return
        // several messages in one chat become one notification with the latest text
        events.filterIsInstance<TradeEvent.Message>().groupBy { it.tradeId to it.fromArbitrator }.forEach { (key, messages) ->
            val (id, arbitrator) = key
            val kind = if (arbitrator) ChatKind.Arbitrator else ChatKind.Trader
            val last = messages.last().message
            val text = last.message.ifBlank { if (last.attachmentsCount > 0) tr("Sent a file") else tr("New message") }
            post(MESSAGES, "chat/$id/$kind", if (arbitrator) tr("Message from the arbitrator") else tr("Message from your trading peer"),
                if (messages.size > 1) tr("{0} new messages. Latest: {1}", messages.size, text) else text, tr("New message in a trade"))
        }
        if (events.any { it is TradeEvent.OfferLost } && state.lostOffers.isNotEmpty()) {
            post(TRADES, "offers", lostOffersTitle(state.lostOffers.size), lostOffersText(state.lostOffers.values), tr("Your offers have news"))
        }
        events.filter { it !is TradeEvent.Message }.forEach { event ->
            val record = state.trades[event.tradeId]
            val (title, text) = when (event) {
                is TradeEvent.OfferTaken -> tr("Your offer was taken") to (record?.view?.explanation ?: tr("A trade has started."))
                is TradeEvent.Progress -> event.view.headline to event.view.explanation
                is TradeEvent.HalfTimeLeft -> tr("Half of the trade time is over") to "${event.view.headline}. ${event.view.explanation}"
                is TradeEvent.Vanished -> tr("A trade is no longer listed") to tr("Your node stopped reporting trade {0}. The app kept its details.", event.tradeId.substringBefore('-'))
                is TradeEvent.Message, is TradeEvent.OfferLost -> return@forEach
            }
            post(TRADES, "trade/${event.tradeId}", title, text, tr("A trade has news"))
        }
    }

    /** The daemon reports the same message again after every start; it is announced once. */
    fun showNetworkMessage(alert: protobuf.Alert, network: String) {
        if (!allowed || alert.message.isBlank()) return
        val seen = context.getSharedPreferences("notifier", Context.MODE_PRIVATE)
        if (seen.getString("networkMessage.$network", null) == alert.signatureAsBase64) return
        seen.edit().putString("networkMessage.$network", alert.signatureAsBase64).apply()
        post(MESSAGES, "offers", tr("Message from the Haveno network"), alert.message, tr("Message from the Haveno network"), tag = NETWORK)
    }

    fun cancel(route: String) {
        if (route == "offers") manager.cancel(NETWORK, ID)
        manager.cancel(route, ID)
        // the system reports the cancelled one for a moment, so leave it out by hand
        if (manager.activeNotifications.none { it.id == ID && it.tag != route }) manager.cancel(SUMMARY_ID)
    }

    /** Once for every version. */
    fun showUpdate(version: String, network: haveno.mobile.core.network.Network) {
        if (!allowed) return
        val seen = context.getSharedPreferences("notifier", Context.MODE_PRIVATE)
        if (seen.getString("update.${network.id}", null) == version) return
        seen.edit().putString("update.${network.id}", version).apply()
        post(MESSAGES, "update", tr("Haveno {0} is available", version), tr("{0} has a new version. Your node runs {1}.", network.name, network.release), tr("A new Haveno version is available"))
    }

    /** Once for every version. */
    fun showAppUpdate(version: String) {
        if (!allowed) return
        val seen = context.getSharedPreferences("notifier", Context.MODE_PRIVATE)
        if (seen.getString("appUpdate", null) == version) return
        seen.edit().putString("appUpdate", version).apply()
        post(MESSAGES, "about", tr("Version {0} of this app is out", version), tr("Tap to see where you get it."), tr("A new version of this app is out"))
    }

    fun showPasswordLost() {
        if (allowed) post(MESSAGES, "backup", passwordLostTitle(), passwordLostText(), tr("Your wallet needs attention"))
    }

    /** Takes back all news, because their trades cannot be opened while another network is in use. */
    fun forget() {
        visibleRoute = null
        manager.activeNotifications.filter { it.id == ID || it.id == SUMMARY_ID }.forEach { manager.cancel(it.tag, it.id) }
    }

    private fun opening(route: String) = PendingIntent.getActivity(
        context, route.hashCode(),
        Intent(context, MainActivity::class.java).putExtra(MainActivity.ROUTE, route).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun post(channel: String, route: String, title: String, text: String, publicText: String, tag: String = route) {
        if (visibleRoute == route) return
        fun base() = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_notification)
        val locked: Notification = base().setContentTitle(context.getString(R.string.app_name)).setContentText(publicText).build()
        manager.notify(tag, ID, base()
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(opening(route)).setAutoCancel(true).setGroup(GROUP).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setCategory(if (channel == MESSAGES) NotificationCompat.CATEGORY_MESSAGE else NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(locked).build())
        // Without an own summary Android bundles four or more by itself, and a tap on that only opens the app.
        manager.notify(SUMMARY_ID, base().setContentTitle(tr("News in your trades")).setContentIntent(opening("trades")).setAutoCancel(true)
            .setGroup(GROUP).setGroupSummary(true).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build())
    }

    companion object {
        const val SERVICE = "service"
        const val ONLINE = "online"
        private const val TRADES = "trades"
        private const val MESSAGES = "messages"
        private const val ID = 7
        private const val NETWORK = "network"
        private const val SUMMARY_ID = 8
        private const val GROUP = "news"
    }
}
