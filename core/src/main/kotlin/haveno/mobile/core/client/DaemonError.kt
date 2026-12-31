package haveno.mobile.core.client

import haveno.mobile.core.money.Xmr
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.StatusRuntimeException
import java.io.IOException
import kotlinx.coroutines.CancellationException

/** Why a daemon call did not succeed, in terms the UI can act on. */
class DaemonError(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {

    enum class Kind {
        /** No connection, or the connection broke. The daemon may or may not have acted on the request. */
        Unreachable,
        /** The daemon did not answer in time. It may still be acting on the request. */
        TimedOut,
        WrongPassword,
        /** Running, but the wallet or network is still starting. */
        NotReady,
        RateLimited,
        /** The daemon refused the request and said why. */
        Rejected,
        /** The desktop client keeps this to itself, like the account, its password, backups and the Monero node. */
        OnlyOnComputer,
        /** The daemon does not know this call: app and daemon versions do not match. */
        Unsupported,
    }

    /** True if a request that changes something may have taken effect, so it must not be reported as failed or blindly repeated. */
    val outcomeUnknown: Boolean get() = kind == Kind.Unreachable || kind == Kind.TimedOut

    /** The network's operators have switched off trading for this version of the daemon. */
    val tradingHalted: Boolean get() = kind == Kind.Rejected && haltPhrases.any { message.orEmpty().contains(it, ignoreCase = true) }

    /** The highest amount the daemon allows, in atomic units, if it refused an offer or trade for being larger. Only its refusal tells: the limit depends on the account and on what was asked for. */
    val amountLimit: Long? get() = if (kind != Kind.Rejected) null else limitPhrase.find(message.orEmpty())?.let { Xmr.parse(it.groupValues[1]) }

    companion object {
        private val limitPhrase = Regex("(?:Amount must be below maximum amount|Trade amount exceeds trade limit) of ([0-9.]+) XMR")
        // the daemon has no call that tells; it only refuses, in the words of whichever part notices first
        private val haltPhrases = listOf("offer version number is too low", "not compatible for trading anymore", "mandatory update was released")
        private val notReadyPhrases = listOf(
            "not yet initialized", "not yet available", "wallet is locked", "account not open", "wait until account services",
        )

        fun from(t: Throwable): DaemonError {
            if (t is CancellationException) throw t
            if (t is DaemonError) return t
            val status = when (t) {
                is StatusException -> t.status
                is StatusRuntimeException -> t.status
                is IOException -> return DaemonError(Kind.Unreachable, t.message ?: "Connection failed", t)
                else -> return DaemonError(Kind.Rejected, t.message ?: t.javaClass.simpleName, t)
            }
            val text = status.description.orEmpty()
            val kind = when (status.code) {
                Status.Code.UNAVAILABLE, Status.Code.CANCELLED, Status.Code.INTERNAL -> Kind.Unreachable
                Status.Code.DEADLINE_EXCEEDED -> Kind.TimedOut
                Status.Code.UNAUTHENTICATED -> Kind.WrongPassword
                Status.Code.RESOURCE_EXHAUSTED -> Kind.RateLimited
                Status.Code.PERMISSION_DENIED -> if (text.contains("calls", ignoreCase = true)) Kind.RateLimited else Kind.Rejected
                Status.Code.UNIMPLEMENTED -> Kind.Unsupported
                else -> if (status.code == Status.Code.FAILED_PRECONDITION && text.contains("desktop application", ignoreCase = true)) Kind.OnlyOnComputer
                    else if (notReadyPhrases.any { text.contains(it, ignoreCase = true) }) Kind.NotReady else Kind.Rejected
            }
            return DaemonError(kind, text.ifBlank { status.code.name.lowercase().replace('_', ' ') }, t)
        }
    }
}
