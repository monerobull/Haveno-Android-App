package haveno.mobile.app.runtime

import android.app.ActivityManager
import android.content.Context
import haveno.mobile.app.BuildConfig
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Settings
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.Endpoint
import haveno.mobile.core.client.HavenoClient
import haveno.mobile.core.network.Network
import haveno.mobile.core.text.Say
import haveno.mobile.core.text.say
import haveno.mobile.core.text.tr
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Installs, starts, supervises and cleanly stops the Haveno daemon of one network on this phone. */
class LocalBackend(
    context: Context, private val network: Network, folder: File, private val settings: Settings,
    private val scope: CoroutineScope, private val log: LogBook,
) {

    sealed interface State {
        data object Stopped : State
        data class Downloading(val what: String, val done: Long, val total: Long) : State
        data object Unpacking : State
        data class Tor(val percent: Int, val problem: Say?) : State
        /** The daemon process is up; from here on its API tells how far it is. */
        data object Daemon : State
        data object Stopping : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Stopped)
    val state: StateFlow<State> = _state
    val installer = Installer(context.filesDir, folder, network)
    private val proot = Proot(File(context.applicationInfo.nativeLibraryDir), installer)
    private val memoryMb = ActivityManager.MemoryInfo().also { (context.getSystemService(ActivityManager::class.java)).getMemoryInfo(it) }.totalMem / 1_000_000
    private val lifecycle = Mutex()
    private var job: Job? = null
    private var closed = false
    private val retry = Channel<Unit>(Channel.CONFLATED)

    val endpoint get() = Endpoint.Local(API_PORT, settings.apiPassword)

    suspend fun start() = lifecycle.withLock {
        // the wish to start may have waited here while the user turned to another network
        if (closed || settings.now.mode != Mode.Local) return@withLock
        if (job?.isActive == true) { retry.trySend(Unit); return@withLock }
        job = scope.launch(Dispatchers.IO) { supervise() }
    }

    /** Lets the daemon save and say goodbye before anything is killed. After [forGood] it cannot be started again, so another network's can. */
    suspend fun stop(forGood: Boolean = false) = lifecycle.withLock {
        if (forGood) closed = true
        val running = job
        job = null
        if (running?.isActive != true && _state.value == State.Stopped) return@withLock
        _state.value = State.Stopping
        withContext(NonCancellable) {
            stopDaemon()
            running?.cancelAndJoin()
            sweep()
        }
        _state.value = State.Stopped
    }

    private suspend fun supervise() {
        var failures = 0
        while (true) {
            val started = System.currentTimeMillis()
            try {
                installer.install({ what, done, total -> _state.value = State.Downloading(what, done, total) }, { _state.value = State.Unpacking })
                runOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                log.add("app", "Backend failed: $t")
                _state.value = State.Failed(friendly(t))
            }
            sweep()
            failures = if (System.currentTimeMillis() - started > 5 * 60_000) 0 else failures + 1
            val wait = if (_state.value !is State.Failed) 1.seconds else (5 * (1 shl failures.coerceAtMost(6))).seconds
            withTimeoutOrNull(wait) { retry.receive() }
        }
    }

    private fun friendly(t: Throwable) = when (t) {
        is java.net.UnknownHostException, is java.net.SocketTimeoutException, is java.net.ConnectException -> tr("No internet connection. The app keeps trying.")
        else -> t.message ?: t.toString()
    }

    /** Returns or throws when the daemon is no longer running. */
    private suspend fun runOnce() {
        if (adoptLeftover()) return
        sweep()
        coroutineScope {
            val tor = launchTor()
            val bootstrapped = CompletableDeferred<Unit>()
            val torExit = async {
                follow(tor, "tor") { line ->
                    Regex("""Bootstrapped (\d+)%""").find(line)?.let {
                        val percent = it.groupValues[1].toInt()
                        if (!bootstrapped.isCompleted) _state.value = State.Tor(percent, null)
                        if (percent == 100) bootstrapped.complete(Unit)
                    }
                    if ("[warn] Problem bootstrapping" in line) (_state.value as? State.Tor)?.let { _state.value = it.copy(problem = say("Tor has trouble connecting. Some networks block it.")) }
                }
            }
            try {
                _state.value = State.Tor(0, null)
                select {
                    bootstrapped.onAwait { }
                    torExit.onAwait { throw IOException(tr("Tor stopped: ") + (log.tail("tor", 1).firstOrNull() ?: tr("no output"))) }
                }
                val daemon = launchDaemon()
                val daemonExit = async { follow(daemon, "daemon") { } }
                _state.value = State.Daemon
                try {
                    select {
                        daemonExit.onAwait { code -> log.add("app", "Daemon exited with $code") }
                        torExit.onAwait { log.add("app", "Tor exited; restarting") }
                    }
                    if (daemonExit.isActive) stopDaemon()
                    else if (System.currentTimeMillis() - daemonStarted < 20_000) {
                        throw IOException(tr("Haveno could not start: ") + log.tail("daemon", 3).joinToString(" "))
                    }
                } finally {
                    quit(daemon); daemonExit.cancel()
                }
            } finally {
                quit(tor); torExit.cancel()
            }
        }
    }

    private var daemonStarted = 0L

    private fun launchTor(): Process {
        File(installer.home, "tor").mkdirs()
        // the control port can publish hidden services, so other apps on the phone must not get in
        File(installer.home, "tor/torrc").writeText(
            """
            SocksPort 127.0.0.1:$SOCKS_PORT
            ControlPort 127.0.0.1:$CONTROL_PORT
            CookieAuthentication 1
            CookieAuthFile /home/tor/control_cookie
            DataDirectory /home/tor/data
            Log notice stdout
            """.trimIndent() + "\n",
        )
        return proot.start("tor", "-f", "/home/tor/torrc")
    }

    private fun launchDaemon(): Process {
        daemonStarted = System.currentTimeMillis()
        val heap = (memoryMb / 2).coerceIn(768, 2048)
        // Creating a wallet looks something up outside Tor even with useTorForXmr=on. Through Tor the names are resolved at the other end.
        File(installer.rootfs, "etc/resolv.conf").writeText(
            if (settings.now.moneroOverTor) "nameserver 127.0.0.1\n" else "nameserver 9.9.9.9\nnameserver 8.8.8.8\n",
        )
        // the data lives outside the Linux environment, so that can be replaced by an update
        return proot.start(
            "java", "-Xmx${heap}m", "-jar", "/home/daemon/daemon.jar",
            "--useTorForXmr=" + if (settings.now.moneroOverTor) "on" else "after_sync",
            "--userDataDir=/home/data", "--appName=${network.dataName}", "--baseCurrencyNetwork=${network.currencyNetwork}",
            "--logLevel=INFO", "--maxMemory=${heap * 6 / 10}", "--disableRateLimits=true", "--ignoreLocalXmrNode=true",
            "--useDevPrivilegeKeys=false", "--nodePort=$NODE_PORT", "--apiPort=$API_PORT", "--apiPassword=${settings.apiPassword}",
            "--passwordRequired=true", "--useNativeXmrWallet=true",
            "--torControlHost=127.0.0.1", "--torControlPort=$CONTROL_PORT",
            "--torControlCookieFile=/home/tor/control_cookie", "--torControlUseSafeCookieAuth",
        )
    }

    private suspend fun follow(process: Process, name: String, onLine: (String) -> Unit): Int = runInterruptible(Dispatchers.IO) {
        try {
            process.inputStream.bufferedReader().forEachLine { log.add(name, it); onLine(it) }
        } catch (_: IOException) {
            // closed because it was killed
        }
        process.waitFor()
    }

    private fun quit(process: Process) {
        process.destroy()
        runCatching { process.inputStream.close() }
    }

    /** If Android killed only the app, the daemon may still be there. It is ours and working, so keep it. */
    private suspend fun adoptLeftover(): Boolean {
        if (Proot.running().values.none { it == "java" }) return false
        log.add("app", "Found a daemon from before")
        if (Proot.running().values.none { it == "tor" }) {
            log.add("app", "Its Tor is gone, so it cannot reach anyone")
            stopDaemon()
            return false
        }
        val answered = withTimeoutOrNull(1.minutes) { while (!answers()) delay(2.seconds); true } ?: return false
        _state.value = State.Daemon
        while (answered && answers() && Proot.running().values.any { it == "tor" }) delay(10.seconds)
        stopDaemon() // does nothing if it is gone already
        return true
    }

    private suspend fun answers(): Boolean = HavenoClient.connect(endpoint).use { client ->
        try { client.version(); true } catch (t: Throwable) { DaemonError.from(t).kind == DaemonError.Kind.TimedOut }
    }

    private suspend fun stopDaemon() {
        if (Proot.running().values.none { it == "java" }) return
        log.add("app", "Asking the daemon to stop")
        try {
            // it waits up to 60 seconds for a wallet that is busy with a slow Monero node, and only then writes its data
            HavenoClient.connect(endpoint).use { it.stop(90.seconds) }
        } catch (t: Throwable) {
            log.add("app", "Stopping: ${DaemonError.from(t).message}")
        }
        withTimeoutOrNull(45.seconds) { while (Proot.running().values.any { it == "java" }) delay(300) }
            ?: log.add("app", "The daemon did not exit by itself")
    }

    private fun sweep() = Proot.kill(Proot.running().keys)

    companion object {
        // different from the legacy app, so both can run side by side
        const val API_PORT = 3211 + BuildConfig.PORT_OFFSET
        const val SOCKS_PORT = 9160 + BuildConfig.PORT_OFFSET
        const val CONTROL_PORT = 9161 + BuildConfig.PORT_OFFSET
        const val NODE_PORT = 9998 + BuildConfig.PORT_OFFSET
    }
}
