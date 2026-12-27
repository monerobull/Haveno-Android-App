package haveno.mobile.core.money

import java.net.URLDecoder

/** What a QR code or a "monero:" link asks for. [amount] in atomic units, if it names one. */
data class MoneroRequest(val address: String, val amount: Long?) {
    companion object {
        private val form = Regex("[1-9A-HJ-NP-Za-km-z]{95}|[1-9A-HJ-NP-Za-km-z]{106}")

        /** Only the shape; the daemon checks the rest. */
        fun isAddress(text: String): Boolean = form.matches(text)

        /** Null if [text] holds no Monero address. An amount that makes no sense is left out rather than guessed. */
        fun parse(text: String): MoneroRequest? {
            val rest = text.trim().let { if (it.startsWith("monero:", ignoreCase = true)) it.substring(7).removePrefix("//") else it }
            val address = rest.substringBefore('?')
            if (!isAddress(address)) return null
            val amount = rest.substringAfter('?', "").split('&').firstOrNull { it.startsWith("tx_amount=") }?.substringAfter('=')
            return MoneroRequest(address, amount?.let { runCatching { Xmr.parse(URLDecoder.decode(it, "UTF-8")) }.getOrNull() }?.takeIf { it > 0 })
        }
    }
}
