package haveno.mobile.core.trade

import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.TradeSource
import haveno.proto.grpc.NotificationMessage
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How often the lists are read when nothing is pushed. */
data class SyncPace(val light: Duration, val full: Duration) {
    companion object {
        val Foreground = SyncPace(10.seconds, 1.minutes)
        val Background = SyncPace(45.seconds, 10.minutes)
        /** Every read crosses Tor twice. */
        val RemoteForeground = SyncPace(25.seconds, 3.minutes)
    }
}

/** Keeps a [TradeLedger] current: pushed messages make it fast, regular reads make it correct. */
class TradeSync(
    private val source: TradeSource,
    private val ledger: TradeLedger,
    private val pace: () -> SyncPace,
    private val onOther: suspend (NotificationMessage) -> Unit = {},
) {
    private val wake = Channel<Boolean>(Channel.CONFLATED)
    @Volatile private var fullWanted = true

    /** Ask for a read now, for example after the user did something. */
    fun poke(full: Boolean = false) {
        if (full) fullWanted = true
        wake.trySend(true)
    }

    suspend fun run() = coroutineScope {
        launch { listen() }
        var sinceFull = Duration.INFINITE
        while (true) {
            val full = fullWanted || sinceFull >= pace().full
            fullWanted = false
            ledger.refresh(full)
            if (full) sinceFull = Duration.ZERO
            // Look again soon after a failure. A starting daemon refuses every read for minutes and logs each one, so ask it less often;
            // the app pokes this loop once the daemon is ready.
            val failed = ledger.state.value.firstError != null || !ledger.state.value.complete
            val wait = if (!failed) pace().light else if (started()) 5.seconds else 20.seconds
            val woken = withTimeoutOrNull(wait) { wake.receive() } != null
            if (woken) delay(300.milliseconds) // let a burst of changes settle
            sinceFull += wait
        }
    }

    private suspend fun started() = try { source.isAppInitialized() } catch (t: Throwable) { DaemonError.from(t); false }

    private suspend fun listen() {
        var backoff = 1.seconds
        while (true) {
            try {
                poke(full = true) // whatever happened while not listening
                source.notifications().collect { message ->
                    backoff = 1.seconds
                    if (ledger.apply(message)) poke()
                    onOther(message)
                }
            } catch (t: Throwable) {
                DaemonError.from(t) // rethrows cancellation
            }
            delay(backoff)
            backoff = minOf(backoff * 2, 60.seconds)
        }
    }
}
