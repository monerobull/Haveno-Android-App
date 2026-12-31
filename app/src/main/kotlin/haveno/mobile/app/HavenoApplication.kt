package haveno.mobile.app

import android.app.Application
import android.content.res.Configuration
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import haveno.mobile.app.data.AppSettings
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Plan
import haveno.mobile.app.data.Settings
import haveno.mobile.app.data.Vault
import haveno.mobile.app.runtime.BackendService
import haveno.mobile.app.runtime.Installer
import haveno.mobile.app.runtime.LocalBackend
import haveno.mobile.app.runtime.LogBook
import haveno.mobile.app.runtime.OnlineService
import haveno.mobile.app.runtime.Tor
import haveno.mobile.app.session.AppUpdates
import haveno.mobile.app.session.Notifier
import haveno.mobile.app.session.Op
import haveno.mobile.app.session.Releases
import haveno.mobile.app.session.Session
import haveno.mobile.app.session.StrangeNode
import haveno.mobile.app.session.SyncWorker
import haveno.mobile.app.session.Updates
import haveno.mobile.app.ui.UPDATE
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.network.Approvals
import haveno.mobile.core.network.HavenoVersion
import haveno.mobile.core.network.Network
import haveno.mobile.core.text.tr
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class HavenoApplication : Application() {
    lateinit var hub: Hub
        private set

    override fun onCreate() {
        super.onCreate()
        hub = Hub(this)
        hub.start()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hub.settings.phoneLanguageChanged()
    }
}

/** Which network the app is with. */
sealed interface Place {
    /** The user has to pick one. */
    data object Nowhere : Place
    sealed interface With : Place { val graph: Graph }
    data class At(override val graph: Graph) : With
    /** Its node is saving its data; nothing new may be started. */
    data class Leaving(override val graph: Graph) : With
}

/** What lives as long as the process, and the way from one network to another. */
class Hub(val app: Application) {
    val log = LogBook()
    private val scope = newScope()
    val vault = Vault()
    val settings = AppSettings(app)
    val releases = Releases(settings)
    val foreground = MutableStateFlow(false)
    val notifier = Notifier(app)
    val tor = Tor(app, log)
    private val moving = Mutex()

    private val _place = MutableStateFlow<Place>(Place.Nowhere)
    val place: StateFlow<Place> = _place
    /** The network in use, unless the app is just leaving it. */
    val graph: Graph? get() = (_place.value as? Place.At)?.graph

    fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, t ->
        Log.e("haveno", "Unexpected", t)
        log.add("app", "Unexpected: " + t.stackTraceToString().take(1500))
    })

    fun start() {
        scope.launch { settings.state.map { it.language }.distinctUntilChanged().collect { notifier.nameChannels() } }
        open(settings.now.selected)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                foreground.value = true
                val graph = graph ?: return
                // from here Android always allows starting the service
                if (graph.wantsNode) BackendService.start(app)
                graph.session.refreshAll()
            }
            override fun onStop(owner: LifecycleOwner) { foreground.value = false }
        })
    }

    private fun open(network: Network?) {
        if (network == null) SyncWorker.schedule(app, false)
        _place.value = if (network == null) Place.Nowhere else Place.At(Graph(this, network).also { it.start() })
    }

    /**
     * Turns to another network, or with null to the list of them. The two never run at the same time: the old one is shut down like when the user
     * stops it and everything that knows it ends, before the choice is stored and the new one opens. If the app dies on the way, it wakes up with the old one.
     */
    fun choose(network: Network?) = move { if (graph?.network?.id == network?.id && _place.value !is Place.Nowhere) null else ({ settings.select(network) }) }

    /** Uses another daemon for a network. If it is the one in use, its node restarts with it. */
    fun change(network: Network) = move(network.id) { { settings.update(network) } }

    /** Runs what [prepare] returns while no network is open, or only while [of] is not, and opens the selected one afterwards. */
    private fun move(of: String? = null, prepare: () -> (() -> Unit)?) {
        scope.launch {
            moving.withLock {
                val act = prepare() ?: return@withLock
                val old = graph
                if (old == null || of != null && old.network.id != of) { act(); if (old == null) open(settings.now.selected); return@withLock }
                log.add("app", "Leaving ${old.network.title}")
                _place.value = Place.Leaving(old)
                old.close()
                notifier.forget()
                act()
                open(settings.now.selected)
                log.add("app", "Now with ${settings.now.selected?.title ?: "no network"}")
                val new = graph
                if (new?.wantsNode == true) {
                    // Android refuses this in the background, but if the old network had a node, the service is still there
                    runCatching { BackendService.start(app) }
                    new.backend.start()
                } else BackendService.stop(app)
            }
        }
    }

    /** Whether there is anything of this network on the phone. */
    fun isUsed(network: Network) = Settings(app, settings.fileOf(network), vault).now.mode != Mode.None

    /** Deletes a network the user added, with its wallet. */
    fun remove(network: Network) {
        scope.launch {
            moving.withLock {
                if (!network.custom || graph?.network?.id == network.id) return@withLock
                settings.remove(network)
                withContext(Dispatchers.IO) { Installer.deleteTree(settings.folderOf(network)) }
            }
        }
    }
}

/** Everything that belongs to one network. Nothing in here is shared with another one, so they cannot mix up wallets, trades or passwords. */
class Graph(val hub: Hub, val network: Network) {
    private val app = hub.app
    val log = hub.log
    val notifier = hub.notifier
    val scope = hub.newScope()
    private val folder: File = hub.settings.folderOf(network)
    val settings = Settings(app, hub.settings.fileOf(network), hub.vault)
    val backend = LocalBackend(app, network, folder, settings, scope, log)
    val session = Session(network, folder, scope, settings, hub.vault, backend, notifier, log, hub.foreground, hub.tor)

    val updates = Updates(network, hub.releases, hub.settings, settings, scope, notifier, hub.foreground, log)

    val appUpdates = AppUpdates(hub.settings, hub.releases, settings, session.route, scope, notifier, hub.foreground, log)

    /** Set if Haveno on the user's computer is a version that is not known to work with this app. */
    val strangeNode: Flow<StrangeNode?> = combine(session.nodeVersion, hub.releases.approvals) { version, approvals ->
        // 1.15.0-SNAPSHOT is as good as 1.15.0
        version?.let { StrangeNode(it, approvals.of(HavenoVersion.ofRelease(it)?.toString().orEmpty())) }?.takeIf { it.verdict != Approvals.Verdict.Works }
    }.distinctUntilChanged()

    val wantsNode: Boolean get() = settings.now.mode == Mode.Local && settings.now.keepRunning

    /** What must be finished before the app may leave this network. Null if nothing. */
    val busy: Flow<String?> = combine(session.operations.all, settings.state, backend.state) { operations, prefs, node ->
        operations.values.firstNotNullOfOrNull { (it as? Op.Running)?.label }
            ?: tr("Restoring your backup").takeIf { prefs.plan == Plan.Backup && node == LocalBackend.State.Daemon }
    }.distinctUntilChanged()

    fun start() {
        scope.launch { settings.state.map { it.mode == Mode.Remote }.distinctUntilChanged().collect { SyncWorker.schedule(app, it) } }
        scope.launch {
            // Android may refuse this while the app is closed. Then it is tried again when the user opens it, and the periodic check goes on meanwhile.
            combine(session.stays, hub.foreground) { stays, _ -> stays }.collect { if (it) runCatching { OnlineService.start(app) }.onFailure { e -> log.add("app", "Staying connected: $e") } }
        }
        session.start()
        updates.start()
        appUpdates.start()
    }

    /** Loads the daemon of [new] while the old one keeps running, and then turns to it. */
    fun install(new: Network) = session.operations.start(UPDATE, tr("Downloading")) {
        val loaded = try {
            Installer(app.filesDir, folder, new).prepare { done, total -> session.operations.relabel(UPDATE, tr("Downloading, {0} of {1} MB", done / 1_000_000, total / 1_000_000)) }
        } catch (e: IOException) {
            // nothing was changed yet, so it is never unknown how it ended
            throw DaemonError(DaemonError.Kind.Rejected, if (e is UnknownHostException || e is SocketException || e is SocketTimeoutException) tr("The download broke off. Try again; it goes on where it stopped.") else e.message ?: tr("The download failed."))
        }
        // whatever began during the download, like a trade step, gets to its end before the node stops
        session.operations.relabel(UPDATE, tr("Waiting for Haveno to finish"))
        session.operations.all.first { all -> all.none { it.key != UPDATE && it.value is Op.Running } }
        hub.change(loaded)
    }

    suspend fun close() {
        backend.stop(forGood = true)
        // whatever may still hang after that only knows the files of this network
        withTimeoutOrNull(15.seconds) { scope.coroutineContext.job.cancelAndJoin() }
    }

    fun startNode() {
        settings.update { copy(keepRunning = true) }
        BackendService.start(app)
    }

    fun stopNode() {
        settings.update { copy(keepRunning = false) }
        scope.launch { backend.stop(); BackendService.stop(app) }
    }
}
