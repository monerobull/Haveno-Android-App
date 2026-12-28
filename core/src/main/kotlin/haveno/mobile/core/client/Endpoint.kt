package haveno.mobile.core.client

import haveno.mobile.core.text.tr
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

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
         * Reads what the remote node prints or encodes in its QR code: `host;password`, a full URL, or a bare host.
         * Plain HTTP is only accepted for onion services, which encrypt and authenticate on their own, and for this device.
         */
        fun parseRemoteUrl(input: String): Result<HttpUrl> {
            val text = input.trim().trimEnd('/')
            if (text.isEmpty()) return Result.failure(IllegalArgumentException(tr("Enter the address of your node")))
            val url = (if ("://" in text) text else "http://$text").toHttpUrlOrNull()
                ?: return Result.failure(IllegalArgumentException(tr("That is not a valid address")))
            val private = url.host.endsWith(".onion") || url.host == "127.0.0.1" || url.host == "localhost"
            if (!url.isHttps && !private) {
                return Result.failure(IllegalArgumentException(tr("Use the node's .onion address, or https:// for other addresses")))
            }
            return Result.success(url)
        }
    }
}
