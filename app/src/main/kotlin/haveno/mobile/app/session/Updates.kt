package haveno.mobile.app.session

import haveno.mobile.app.BuildConfig
import haveno.mobile.app.data.AppSettings
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Settings
import haveno.mobile.app.runtime.Artifact
import haveno.mobile.app.runtime.LogBook
import haveno.mobile.core.network.Approvals
import haveno.mobile.core.network.DaemonRelease
import haveno.mobile.core.network.Network
import haveno.mobile.core.network.Update
import haveno.mobile.core.text.tr
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import okhttp3.Request

/** Looks at the releases of networks, and at the list of Haveno versions that work with this app. */
class Releases(private val settings: AppSettings) {
    private val http by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

    private suspend fun load(): Approvals = runInterruptible(Dispatchers.IO) {
        http.newCall(Request.Builder().url(BuildConfig.APPROVALS).build()).execute().use { answer ->
            if (!answer.isSuccessful) throw IOException(tr("The list of versions that work with this app could not be loaded ({0}).", answer.code))
            val text = answer.body.string()
            parse(text)?.also { settings.setApprovals(text) } ?: throw IOException(tr("The list of versions that work with this app could not be read."))
        }
    }

    /** The last list that was loaded is good enough to look at a new network, but not for an update: a version may have turned out to be bad since. */
    private suspend fun loadOrLast(): Approvals = try { load() } catch (_: IOException) { parse(settings.approvals) ?: parse("")!! }

    private fun parse(text: String) = Approvals.parse(text, BuildConfig.DAEMON_SUPPORTED, BuildConfig.INTERFACE)
    private fun reader(approvals: Approvals) = DaemonRelease(http, Artifact.abi ?: throw IOException(tr("Haveno needs a 64-bit phone.")), approvals)

    suspend fun look(link: String, id: String, key: String?): Network = reader(loadOrLast()).look(link, id, key)
    suspend fun update(network: Network): Update = reader(load()).update(network)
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
            _state.value = State(problem = if (e is java.net.UnknownHostException) tr("No internet connection.") else e.message ?: tr("No answer"))
        } finally { checking.unlock() }
    }
}
