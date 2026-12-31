package haveno.mobile.app.session

import haveno.mobile.app.BuildConfig
import haveno.mobile.app.data.AppSettings
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Settings
import haveno.mobile.app.runtime.Artifact
import haveno.mobile.app.runtime.LogBook
import haveno.mobile.core.client.Endpoint
import haveno.mobile.core.network.AppRelease
import haveno.mobile.core.network.Approvals
import haveno.mobile.core.network.DaemonRelease
import haveno.mobile.core.network.HavenoVersion
import haveno.mobile.core.network.Network
import haveno.mobile.core.network.Update
import haveno.mobile.core.text.tr
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import okhttp3.Request

/** Looks at the releases of networks, and at the list of Haveno versions that work with this app. */
class Releases(private val settings: AppSettings) {
    private val http by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

    private val _approvals = MutableStateFlow(parse(settings.approvals) ?: parse("")!!)
    /** The last list that was loaded, or what the app was made for. */
    val approvals: StateFlow<Approvals> = _approvals

    /** Over Tor everything takes longer. */
    private fun through(proxy: Proxy) = if (proxy == Proxy.NO_PROXY) http else http.newBuilder().proxy(proxy).connectTimeout(60, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    suspend fun load(proxy: Proxy = Proxy.NO_PROXY): Approvals = runInterruptible(Dispatchers.IO) {
        through(proxy).newCall(Request.Builder().url(BuildConfig.APPROVALS).build()).execute().use { answer ->
            if (!answer.isSuccessful) throw IOException(tr("The list of versions that work with this app could not be loaded ({0}).", answer.code))
            val text = answer.body.string()
            parse(text)?.also { settings.setApprovals(text); _approvals.value = it } ?: throw IOException(tr("The list of versions that work with this app could not be read."))
        }
    }

    /** The last list that was loaded is good enough to look at a new network, but not for an update: a version may have turned out to be bad since. */
    private suspend fun loadOrLast(): Approvals = try { load() } catch (_: IOException) { approvals.value }

    private fun parse(text: String) = Approvals.parse(text, BuildConfig.DAEMON_SUPPORTED, BuildConfig.INTERFACE)
    private fun reader(approvals: Approvals) = DaemonRelease(http, Artifact.abi ?: throw IOException(tr("Haveno needs a 64-bit phone.")), approvals)

    suspend fun look(link: String, id: String, key: String?): Network = reader(loadOrLast()).look(link, id, key)
    suspend fun update(network: Network): Update = reader(load()).update(network)
    suspend fun latestApp(proxy: Proxy): HavenoVersion? = AppRelease.latest(through(proxy), BuildConfig.APP_LINK)
}

/** The user's computer runs a [version] of Haveno that is not known to work with this app. */
data class StrangeNode(val version: String, val verdict: Approvals.Verdict)

private fun problemOf(e: Exception) = if (e is java.net.UnknownHostException) tr("No internet connection.") else e.message ?: tr("No answer")

/** Whether there is a newer version of this app. Only tells; the user gets it. */
class AppUpdates(
    private val app: AppSettings, private val releases: Releases, private val settings: Settings, private val route: StateFlow<Endpoint?>,
    private val scope: CoroutineScope, private val notifier: Notifier, private val foreground: StateFlow<Boolean>, private val log: LogBook,
) {
    /** How the last check went that the user asked for. [done] is false until one got an answer. */
    data class State(val checking: Boolean = false, val done: Boolean = false, val problem: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** The newer version, if there is one and the user wants to know: by the daily check, or by having asked just now. */
    val found: Flow<String?> = combine(app.state, _state) { it, asked -> it.latestApp.takeIf { latest -> (it.checkUpdates || asked.done) && isNewer(latest) } }.distinctUntilChanged()

    fun start() {
        scope.launch {
            // with another mode nothing may go on that was meant for the way of the old one
            settings.state.map { it.mode }.distinctUntilChanged().collectLatest { mode -> if (mode != Mode.None) keepLooking(mode) }
        }
    }

    /** Looks right now, also if the daily check is off. Only for Haveno on this phone: the question does not go through a proxy. */
    fun check() {
        if (settings.now.mode != Mode.Local || _state.value.checking) return
        _state.value = State(checking = true)
        scope.launch {
            val problem = look(Proxy.NO_PROXY, Mode.Local)
            _state.value = State(done = problem == null, problem = problem)
        }
    }

    private suspend fun keepLooking(mode: Mode) {
        while (true) {
            app.state.first { it.checkUpdates }
            val wait = app.nextAppCheck - System.currentTimeMillis()
            // much later than a day can only mean that the clock was changed
            if (wait in 1..DAY) { delay(minOf(wait, 10 * 60_000L)); continue }
            // Whoever hides behind Tor must not be seen by GitHub. So with Haveno on a computer this takes the way that just led there, or none.
            val proxy = if (mode == Mode.Remote) route.filterIsInstance<Endpoint.Remote>().first().javaProxy() else { delay(1.minutes); Proxy.NO_PROXY }
            if (app.now.checkUpdates) look(proxy, mode)
        }
    }

    /** Returns what went wrong. */
    private suspend fun look(proxy: Proxy, mode: Mode): String? {
        try {
            // which Haveno versions work may have changed since the app came out; for the node on this phone Updates loads it
            if (mode == Mode.Remote) releases.load(proxy)
            val latest = releases.latestApp(proxy)
            log.add("app", "Latest release of the app: $latest")
            app.nextAppCheck = System.currentTimeMillis() + DAY
            if (latest == null) return null
            app.setLatestApp(latest.toString())
            if (isNewer(latest.toString()) && !foreground.value) notifier.showAppUpdate(latest.toString())
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.add("app", "Looking for a new version of the app: $e")
            app.nextAppCheck = System.currentTimeMillis() + DAY / 24
            return problemOf(e)
        }
    }

    private fun isNewer(latest: String): Boolean {
        val (new, now) = HavenoVersion.parse(latest) to HavenoVersion.ofRelease(BuildConfig.VERSION_NAME)
        return new != null && now != null && new > now
    }

    private companion object { const val DAY = 24 * 60 * 60_000L }
}

/** Whether there is a newer daemon for the network in use. Looks once a day while the node runs on this phone. */
class Updates(
    private val network: Network, private val releases: Releases, private val app: AppSettings, private val settings: Settings,
    private val scope: CoroutineScope, private val notifier: Notifier, private val foreground: StateFlow<Boolean>, private val log: LogBook,
) {
    /** [found] is null until the first answer. */
    data class State(val checking: Boolean = false, val found: Update? = null, val problem: String? = null, val checkedAt: Long? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val checking = Mutex()

    fun start() {
        scope.launch {
            settings.state.first { it.mode == Mode.Local }
            delay(1.minutes) // the node needs the connection more
            while (true) {
                app.state.first { it.checkUpdates }
                look()
                delay(if (_state.value.problem == null) 24.hours else 1.hours)
            }
        }
    }

    fun check() { scope.launch { look() } }

    private suspend fun look() {
        if (!checking.tryLock()) return
        try {
            _state.update { it.copy(checking = true, problem = null) }
            val found = releases.update(network)
            _state.value = State(found = found, checkedAt = System.currentTimeMillis())
            log.add("app", "Update of ${network.release}: " + if (found is Update.Ready) found.version else found)
            if (found is Update.Ready && !foreground.value) notifier.showUpdate(found.version, network)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.add("app", "Looking for an update: $e")
            // what was found before may no longer be right, for example if a version was withdrawn
            _state.value = State(problem = problemOf(e))
        } finally { checking.unlock() }
    }
}
