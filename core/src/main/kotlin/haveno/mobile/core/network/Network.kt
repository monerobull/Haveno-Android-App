package haveno.mobile.core.network

import haveno.mobile.core.text.tr
import java.io.StringReader
import java.util.Base64
import java.util.Properties

/** A file to load. Without a checksum it was offered by a server that does not give one, and what is inside gets checked instead. */
data class Download(val url: String, val bytes: Long, val sha256: String?)

/** Shares of the trade amount. [makerForBoth] applies if the buyer needs no deposit. */
data class Fees(val maker: Double, val taker: Double, val makerForBoth: Double) {
    init { require(listOf(maker, taker, makerForBoth).all { it in 0.0..0.2 }) { "Not a trading fee: $this" } }
    override fun toString() = listOf(maker, taker, makerForBoth).joinToString(" ")

    companion object {
        fun parse(text: String) = text.trim().split(' ').map { it.toDouble() }.let { require(it.size == 3); Fees(it[0], it[1], it[2]) }
    }
}

/** One Haveno network: whose traders the user meets, and the daemon that takes part in it. */
data class Network(
    /** Names the folder of everything the app keeps for this network, so it must never change. */
    val id: String,
    val name: String,
    /** Play money. */
    val test: Boolean,
    /** Folder of the daemon's data, also inside a backup. */
    val dataName: String,
    val traditional: Fees,
    val crypto: Fees,
    val version: String,
    /** By processor, as Android names them. */
    val daemon: Map<String, Download>,
    /** What the user entered to add this network. Null for those that come with the app. */
    val link: String? = null,
    /** Number of the network's own release. It can be higher than [version], which networks do not always raise for a small fix. */
    val release: String = version,
    /** When the network signed this daemon, in seconds. Null without a signature. */
    val signed: Long? = null,
    /** The network's public key. Only daemons it signed are accepted as updates. Null if the network does not sign. */
    val key: String? = null,
    /** What the daemon would call its folder if nobody told it. Differs from [dataName] if that was chosen by hand. */
    val ownName: String = dataName,
) {
    init {
        require(Regex("[a-z0-9-]+").matches(id)) { "Not a network id: $id" }
        require(DATA_NAME.matches(dataName)) { "Not a folder name: $dataName" }
    }

    val custom: Boolean get() = link != null
    val kind: String get() = if (test) tr("Testnet") else tr("Mainnet")
    val title: String get() = tr("{0} ({1})", name, kind)
    /** What the daemon calls it. */
    val currencyNetwork: String get() = if (test) TEST else MAIN

    /** The daemon of [update] with everything that depends on it. What makes up this network, like its folder and its key, stays. */
    fun updated(update: Network) = copy(version = update.version, release = update.release, traditional = update.traditional, crypto = update.crypto, daemon = update.daemon, signed = update.signed)

    /** Whether [other] is a later release of the same network. */
    fun isOlderThan(other: Network): Boolean {
        val (mine, its) = listOf(release, other.release).map { HavenoVersion.parse(it) ?: return false }
        return its > mine
    }

    fun write(): String = buildMap {
        put("id", id); put("name", name); put("network", currencyNetwork); put("haveno.appName", dataName)
        put("fee.traditional", traditional); put("fee.crypto", crypto); put("daemon.version", version)
        daemon.forEach { (abi, file) -> put("daemon.$abi.url", file.url); put("daemon.$abi.bytes", file.bytes); file.sha256?.let { put("daemon.$abi.sha256", it) } }
        link?.let { put("link", it) }
        put("daemon.release", release); put("haveno.ownName", ownName)
        signed?.let { put("daemon.signed", it) }
        key?.let { put("key", Base64.getEncoder().encodeToString(it.toByteArray())) }
    }.map { (key, value) -> "$key=" + value.toString().replace("\\", "\\\\").replace("\n", " ") }.joinToString("\n")

    companion object {
        val ABIS = listOf("arm64-v8a", "x86_64")
        private const val MAIN = "XMR_MAINNET"
        private const val TEST = "XMR_STAGENET"
        /** It becomes a folder and an argument of a program, and may come from a stranger's file. */
        internal val DATA_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

        /** Reads what [write] or `tools/network.py` wrote. */
        fun read(text: String): Network {
            val p = Properties().apply { load(StringReader(text)) }
            fun get(key: String) = requireNotNull(p.getProperty(key)) { "$key is missing" }
            return Network(
                id = get("id"), name = get("name"),
                test = when (val network = get("network")) { MAIN -> false; TEST -> true; else -> throw IllegalArgumentException("Unknown network $network") },
                dataName = get("haveno.appName"), traditional = Fees.parse(get("fee.traditional")), crypto = Fees.parse(get("fee.crypto")),
                version = get("daemon.version"),
                daemon = ABIS.filter { p.getProperty("daemon.$it.url") != null }.associateWith { abi ->
                    Download(get("daemon.$abi.url"), get("daemon.$abi.bytes").toLong(), p.getProperty("daemon.$abi.sha256"))
                },
                link = p.getProperty("link"),
                release = p.getProperty("daemon.release") ?: get("daemon.version"),
                signed = p.getProperty("daemon.signed")?.toLong(),
                key = p.getProperty("key")?.let { Base64.getDecoder().decode(it).decodeToString() },
                ownName = p.getProperty("haveno.ownName") ?: get("haveno.appName"),
            )
        }
    }
}
