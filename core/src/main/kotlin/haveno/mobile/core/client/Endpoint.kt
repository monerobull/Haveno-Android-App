package haveno.mobile.core.client

import haveno.mobile.core.text.tr
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What Haveno on a computer shows under Account, Mobile, and a remote node when it starts, also as a QR code: the address and the password for this phone.
 * With [key], Tor only leads to the address if it has that key too. The app cannot use it on its own: it belongs into Orbot.
 */
class Pairing private constructor(val address: String, val password: String, val key: String?) {
    companion object {
        /** Where the desktop client and the remote node listen for phones. Their codes do not name the port. */
        const val PORT = 2134

        /** A private x25519 key in base32, the way Tor and Orbot take it. */
        private val keyFormat = Regex("[A-Z2-7]{52}")

        /** Reads `address;password` or `address;password;key`, or returns null if [text] is something else. */
        fun parse(text: String): Pairing? {
            val parts = text.split(';').map { it.trim() }
            if (parts.size !in 2..3 || parts[1].isEmpty() || Endpoint.parseRemoteUrl(parts[0]).isFailure) return null
            val key = parts.getOrNull(2)
            return if (key == null || keyFormat.matches(key)) Pairing(parts[0], parts[1], key) else null
        }
    }
}

/** Where the daemon is reached. */
sealed interface Endpoint {
    val password: String

    /** Stable name of the daemon behind this endpoint, used to keep one daemon's saved trades apart from another's. */
    val id: String

    data class Local(val port: Int, override val password: String) : Endpoint {
        override val id get() = "local"
        override fun toString() = "Local(port=$port)"
    }

    data class Remote(val url: HttpUrl, override val password: String, val proxy: InetSocketAddress?) : Endpoint {
        override val id: String
            get() = "remote-" + MessageDigest.getInstance("SHA-256").digest("${url.host}:${url.port}".toByteArray())
                .take(12).joinToString("") { "%02x".format(it) }

        fun javaProxy(): Proxy = proxy?.let { Proxy(Proxy.Type.SOCKS, it) } ?: Proxy.NO_PROXY
        override fun toString() = "Remote($url)"
    }

    companion object {
        /**
         * Reads a full URL or a bare host. A bare onion address gets the port that Haveno uses for phones. One with a scheme is taken as it is,
         * so an address that was saved without a port still means the same.
         * Plain HTTP is only accepted for onion services, which encrypt and authenticate on their own, and for this device.
         */
        fun parseRemoteUrl(input: String): Result<HttpUrl> {
            val text = input.trim().trimEnd('/')
            if (text.isEmpty()) return Result.failure(IllegalArgumentException(tr("Enter the address")))
            val full = "://" in text
            val url = (if (full) text else "http://$text").toHttpUrlOrNull()
                ?: return Result.failure(IllegalArgumentException(tr("That is not a valid address")))
            val private = url.host.endsWith(".onion") || url.host == "127.0.0.1" || url.host == "localhost"
            if (!url.isHttps && !private) {
                return Result.failure(IllegalArgumentException(tr("Use the .onion address, or https:// for other addresses")))
            }
            val portMissing = !full && ':' !in text.substringBefore('/') && url.host.endsWith(".onion")
            return Result.success(if (portMissing) url.newBuilder().port(Pairing.PORT).build() else url)
        }
    }
}
