package haveno.mobile.app

import android.app.Application
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Settings
import haveno.mobile.app.data.Vault
import haveno.mobile.app.runtime.BackendService
import haveno.mobile.app.runtime.LocalBackend
import haveno.mobile.app.runtime.LogBook
import haveno.mobile.app.session.Notifier
import haveno.mobile.app.session.Session
import haveno.mobile.app.session.SyncWorker
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class HavenoApplication : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
        graph.start()
    }
}

/** Everything that lives as long as the process. */
class Graph(private val app: Application) {
    val log = LogBook()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, t ->
        Log.e("haveno", "Unexpected", t)
        log.add("app", "Unexpected: " + t.stackTraceToString().take(1500))
    })
    private val vault = Vault()
    val settings = Settings(app, vault)
    val foreground = MutableStateFlow(false)
    val notifier = Notifier(app)
    val backend = LocalBackend(app, settings, scope, log)
    val session = Session(app, scope, settings, vault, backend, notifier, log, foreground)

    fun start() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                foreground.value = true
                // from here Android always allows starting the service
                if (settings.now.mode == Mode.Local && settings.now.keepRunning) BackendService.start(app)
                session.refreshAll()
            }
            override fun onStop(owner: LifecycleOwner) { foreground.value = false }
        })
        scope.launch { settings.state.map { it.mode == Mode.Remote }.distinctUntilChanged().collect { SyncWorker.schedule(app, it) } }
        session.start()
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
