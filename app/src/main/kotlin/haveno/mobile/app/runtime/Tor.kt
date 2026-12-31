package haveno.mobile.app.runtime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.Network
import android.os.IBinder
import android.os.SystemClock
import haveno.mobile.core.client.Pairing
import java.io.File
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.freehaven.tor.control.TorControlConnection
import org.torproject.jni.TorService

/**
 * The Tor that is part of the app, for the way to Haveno on another computer. The node on this phone has its own, next to it.
 * There is one for all networks, because Tor can only run once in a process. Between two uses it stays loaded but offline: it then needs no
 * power, and is back much sooner than after a start.
 */
class Tor(private val context: Context, private val log: LogBook) {
    private val user = Mutex()
    private var bound: ServiceConnection? = null
    private var control: TorControlConnection? = null
    private val folder: File get() = context.getDir("TorService", Context.MODE_PRIVATE) // where the library looks for its files

    /** The network the phone uses for the internet, null while it has none. Tor takes minutes to notice by itself that it changed. */
    val internet: Flow<Network?> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(network) }
            override fun onLost(network: Network) { trySend(null) }
        }
        trySend(manager.activeNetwork)
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.conflate().distinctUntilChanged()

    /**
     * Goes online, runs [block] with the port of the proxy, and goes offline when it ends. [key] opens the onion service [host] if that asks for one.
     * Throws an [IOException] if Tor does not start or stops.
     */
    suspend fun online(host: String, key: String?, onProgress: (percent: Int, waited: Duration) -> Unit, block: suspend (port: Int) -> Unit) = user.withLock {
        try {
            val tor = control ?: start().also { control = it }
            try {
                tor.ask { setConf("DisableNetwork", "0") }
                // Only now: with every change of its settings Tor forgets the keys it was given this way. On the phone the key is only stored encrypted, by the settings.
                if (key != null && host.endsWith(".onion")) tor.ask { onionClientAuthAdd(host.removeSuffix(".onion").substringAfterLast('.'), Pairing.keyForTor(key)) }
                val port = tor.ask { getInfo("net/listeners/socks") }.let { Regex(":(\\d+)").find(it)?.groupValues?.get(1)?.toInt() } ?: throw IOException("Tor opened no port")
                val from = SystemClock.elapsedRealtime()
                var last = -1
                while (true) {
                    val phase = tor.ask { getInfo("status/bootstrap-phase") }
                    val percent = Regex("PROGRESS=(\\d+)").find(phase)?.groupValues?.get(1)?.toInt() ?: 0
                    val waited = (SystemClock.elapsedRealtime() - from).milliseconds
                    if (percent != last) log.add("tor", "$percent % after $waited" + if ("WARN" in phase) ": $phase" else "")
                    last = percent
                    if (percent >= 100) break
                    onProgress(percent, waited)
                    delay(300)
                }
                coroutineScope {
                    val watching = launch { while (true) { delay(1.minutes); tor.ask { getInfo("version") } } }
                    block(port)
                    watching.cancel()
                }
            } finally {
                withContext(NonCancellable) { tor.ask { setConf("DisableNetwork", "1") } }
                log.add("tor", "Offline")
            }
        } catch (e: IOException) {
            log.add("tor", "$e")
            stop()
            throw e
        }
    }

    private suspend fun start(): TorControlConnection {
        val since = SystemClock.elapsedRealtime()
        withContext(Dispatchers.IO) {
            // The port is a free one, so Orbot can run next to it. Offline until it is needed.
            File(folder, "torrc").writeText("ClientOnly 1\nSocksPort 127.0.0.1:auto\nHTTPTunnelPort 0\nDisableNetwork 1\nDormantCanceledByStartup 1\nAvoidDiskWrites 1\nSafeLogging 1\n")
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {}
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        bound = connection
        if (!context.bindService(Intent(context, TorService::class.java), connection, Context.BIND_AUTO_CREATE)) throw IOException("Tor cannot be started")
        val socket = File(folder, "data/ControlSocket").path
        while (true) {
            try {
                val tor = runInterruptible(Dispatchers.IO) {
                    val local = LocalSocket().apply { connect(LocalSocketAddress(socket, LocalSocketAddress.Namespace.FILESYSTEM)) }
                    TorControlConnection(local.inputStream, local.outputStream).apply { launchThread(true) }
                }
                tor.ask { authenticate(ByteArray(0)) }
                log.add("tor", "Tor ${tor.ask { getInfo("version") }} started in ${SystemClock.elapsedRealtime() - since} ms")
                return tor
            } catch (e: IOException) {
                // not there yet
                if (SystemClock.elapsedRealtime() - since > 30_000) throw IOException("Tor did not start", e)
                delay(100)
            }
        }
    }

    private fun stop() {
        control = null
        bound?.let { runCatching { context.unbindService(it) } }
        bound = null
    }

    private suspend fun <T> TorControlConnection.ask(question: TorControlConnection.() -> T): T = try {
        withTimeout(10.seconds) { runInterruptible(Dispatchers.IO) { question() } }
    } catch (e: TimeoutCancellationException) { throw IOException("Tor does not answer", e) }
}
