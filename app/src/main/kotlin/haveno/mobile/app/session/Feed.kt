package haveno.mobile.app.session

import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.HavenoClient
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The last value read, plus whether the latest attempt to read it failed. */
data class Loaded<T>(val value: T? = null, val error: DaemonError? = null, val loading: Boolean = false)

/** Something read from the daemon again and again while someone looks at it. */
class Feed<T>(
    scope: CoroutineScope,
    clients: StateFlow<HavenoClient?>,
    private val every: () -> Duration,
    private val read: suspend HavenoClient.() -> T,
) {
    private val _state = MutableStateFlow(Loaded<T>())
    val state: StateFlow<Loaded<T>> = _state
    private val wake = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            combine(_state.subscriptionCount.map { it > 0 }.distinctUntilChanged(), clients) { watched, client -> client.takeIf { watched } }
                .distinctUntilChanged()
                .collectLatest { client ->
                    while (client != null) {
                        _state.update { it.copy(loading = true) }
                        val result = runCatching { client.read() }
                        val error = result.exceptionOrNull()?.let(DaemonError::from)
                        // an answer of null is an answer: there is nothing any more
                        _state.update { Loaded(if (error == null) result.getOrNull() else it.value, error) }
                        withTimeoutOrNull(if (error != null) minOf(every(), RETRY) else every()) { wake.receive() }
                    }
                }
        }
    }

    fun refresh() { wake.trySend(Unit) }

    /** Forgets everything, for when the app starts talking to another daemon. */
    fun reset() { _state.value = Loaded() }

    private companion object { val RETRY = kotlin.time.Duration.parse("5s") }
}
