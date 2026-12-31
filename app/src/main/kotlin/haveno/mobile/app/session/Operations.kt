package haveno.mobile.app.session

import haveno.mobile.app.ui.xmr
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.text.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface Op {
    data class Running(val label: String) : Op
    /** [unknown] means it may have worked after all: the answer got lost, not the request. */
    data class Failed(val message: String, val unknown: Boolean) : Op
    data object Done : Op
}

/**
 * Things the user asked for that take a while. They belong to the app and not to a screen, so leaving the screen or
 * turning the phone neither cancels them nor hides how they ended, and the same thing cannot be started twice.
 */
class Operations(private val scope: CoroutineScope, private val onError: (DaemonError) -> Unit = {}, private val onSettled: () -> Unit) {
    private val _all = MutableStateFlow<Map<String, Op>>(emptyMap())
    val all: StateFlow<Map<String, Op>> = _all

    fun start(key: String, label: String, block: suspend () -> Unit) {
        synchronized(this) {
            if (_all.value[key] is Op.Running) return
            _all.update { it + (key to Op.Running(label)) }
        }
        scope.launch {
            val result = try {
                block()
                Op.Done
            } catch (t: Throwable) {
                val error = DaemonError.from(t)
                onError(error)
                Op.Failed(error.friendly(changing = true), error.outcomeUnknown)
            }
            _all.update { it + (key to result) }
            onSettled()
        }
    }

    /** Tells how far a running operation is. */
    fun relabel(key: String, label: String) = _all.update { if (it[key] is Op.Running) it + (key to Op.Running(label)) else it }

    fun clear(key: String) = _all.update { if (it[key] is Op.Running) it else it - key }
}

val HALTED: String get() = tr("The Haveno network has stopped trading for this version. Look for an update under More, Haveno version. Until then nobody can take or publish offers, and steps in running trades may be refused; what is locked in a trade stays locked until then. The rest of your Monero is not affected.")

fun DaemonError.friendly(changing: Boolean = false): String = if (tradingHalted) HALTED else when (kind) {
    DaemonError.Kind.Unreachable ->
        if (changing) tr("The connection broke before an answer came. It may still have worked, so check before trying again.") else tr("No connection to Haveno.")
    DaemonError.Kind.TimedOut ->
        if (changing) tr("No answer yet. It may still be going on, so check before trying again.") else tr("Haveno did not answer in time.")
    DaemonError.Kind.WrongPassword -> tr("The node refused the password.")
    DaemonError.Kind.NotReady -> tr("Haveno is still starting. Try again in a moment.")
    DaemonError.Kind.RateLimited -> tr("Too many requests. Try again in a moment.")
    DaemonError.Kind.OnlyOnComputer -> tr("This can only be done in Haveno on your computer.")
    DaemonError.Kind.Unsupported -> tr("This node runs a different Haveno version that cannot do this.")
    DaemonError.Kind.Rejected -> amountLimit?.let { tr("The amount is too high. Haveno allows at most {0} with this payment account for such a trade.", xmr(it)) } ?: message.orEmpty().substringAfterLast("Exception: ").trim().replaceFirstChar { it.uppercase() }.ifEmpty { tr("Haveno refused this.") }
}
