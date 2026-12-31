package haveno.mobile.app.data

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Mode { None, Local, Remote }

/** What still has to happen with a new installation once the daemon answers. */
enum class Plan { None, Create, Seed, Backup }

/** What leads to Haveno on another computer. */
enum class Way {
    /** The Tor in this app. */
    OwnTor,
    /** [Prefs.proxy], because the user wants it so. */
    Orbot,
    /** [Prefs.proxy], because 0.2.3 and older knew nothing else. Orbot may have a key that the app does not know, so it stays like this until a new code is scanned. */
    OrbotBefore,
}

data class Prefs(
    val mode: Mode,
    val plan: Plan,
    val remoteUrl: String,
    /** Remote mode: whether [remoteUrl] is the desktop client. If not, it is a daemon without a user interface, like everything that 0.2.2 and older saved. */
    val desktop: Boolean,
    /** Remote mode: how to get to [remoteUrl]. */
    val way: Way,
    /** host:port of the Tor SOCKS proxy that leads to the computer, or empty for a direct connection. */
    val proxy: String,
    /** Remote mode: the [remoteUrl] that had an open trade or an instant offer when the app last looked. The app's own Tor then stays connected. */
    val stayWith: String,
    /** Remote mode: the app's own Tor stays connected also when nothing is open. */
    val alwaysConnected: Boolean,
    /** Local mode: whether the node should be running, also after a reboot. */
    val keepRunning: Boolean,
    val currency: String,
    /** Whether the user confirmed having written down the seed. */
    val seedSaved: Boolean,
    /** Whether the user confirmed having written down the account password, without which a backup is worthless. */
    val passwordSaved: Boolean,
    val sizeAccepted: Boolean,
    /** Local mode: reach Monero nodes only through Tor, also while the wallet catches up. Slower. */
    val moneroOverTor: Boolean,
    /** Signature of the last message from the network that the user has put away. */
    val messageRead: String,
    /** Version of Haveno on the user's computer for which the warning on every tab was put away. */
    val versionAccepted: String,
) {
    val ownTor: Boolean get() = way == Way.OwnTor
    /** Uses Orbot only because there was nothing else. */
    val oldOrbot: Boolean get() = way == Way.OrbotBefore && proxy == Settings.DEFAULT_PROXY
}

/** Settings and passwords for one network. [file] belongs to that network alone. */
class Settings(context: Context, file: String, private val vault: Vault) {
    private val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Prefs> = _state
    val now: Prefs get() = _state.value

    private fun read() = Prefs(
        mode = enum("mode", Mode.None),
        plan = enum("plan", Plan.None),
        remoteUrl = prefs.getString("remoteUrl", "")!!,
        desktop = prefs.getBoolean("desktop", false),
        way = enum("way", if (enum("mode", Mode.None) == Mode.Remote) Way.OrbotBefore else Way.OwnTor),
        proxy = prefs.getString("proxy", DEFAULT_PROXY)!!,
        stayWith = prefs.getString("stayWith", "")!!,
        alwaysConnected = prefs.getBoolean("alwaysConnected", false),
        keepRunning = prefs.getBoolean("keepRunning", true),
        currency = prefs.getString("currency", "")!!,
        seedSaved = prefs.getBoolean("seedSaved", false),
        passwordSaved = prefs.getBoolean("passwordSaved", false),
        sizeAccepted = prefs.getBoolean("sizeAccepted", false),
        moneroOverTor = prefs.getBoolean("moneroOverTor", false),
        messageRead = prefs.getString("messageRead", "")!!,
        versionAccepted = prefs.getString("versionAccepted", "")!!,
    )

    private inline fun <reified T : Enum<T>> enum(key: String, default: T): T =
        prefs.getString(key, null)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

    @Synchronized
    fun update(change: Prefs.() -> Prefs) {
        val new = _state.value.change()
        // written at once: a lost "plan" or "mode" after a crash would leave the app and the daemon disagreeing
        prefs.edit(commit = true) {
            putString("mode", new.mode.name); putString("plan", new.plan.name)
            putString("remoteUrl", new.remoteUrl); putBoolean("desktop", new.desktop); putString("proxy", new.proxy)
            putString("way", new.way.name); putString("stayWith", new.stayWith); putBoolean("alwaysConnected", new.alwaysConnected)
            putBoolean("keepRunning", new.keepRunning)
            putString("currency", new.currency); putBoolean("seedSaved", new.seedSaved)
            putBoolean("passwordSaved", new.passwordSaved)
            putBoolean("sizeAccepted", new.sizeAccepted)
            putBoolean("moneroOverTor", new.moneroOverTor); putString("messageRead", new.messageRead)
            putString("versionAccepted", new.versionAccepted)
        }
        _state.value = new
    }

    /** What was read or stored since the app started, in case the phone loses its key meanwhile. See [Vault.decrypt]. */
    private val seen = ConcurrentHashMap<String, String>()

    private fun stored(name: String): String? =
        prefs.getString("secret.$name", null)?.let { vault.decrypt(Base64.decode(it, Base64.NO_WRAP)) }?.decodeToString()

    @Synchronized
    private fun secret(name: String): String? {
        if (!prefs.contains("secret.$name")) return null
        stored(name)?.let { seen[name] = it; return it }
        return seen[name]?.also { runCatching { setSecret(name, it) } }
    }

    @Synchronized
    private fun setSecret(name: String, value: String?) {
        prefs.edit(commit = true) {
            if (value == null) remove("secret.$name")
            else putString("secret.$name", Base64.encodeToString(vault.encrypt(value.toByteArray()), Base64.NO_WRAP))
        }
        if (value == null) seen.remove(name) else seen[name] = value
    }

    /** Opens the Haveno account of the current mode. Generated unless the user chose one. */
    var accountPassword: String?
        get() = secret("account.${now.mode}")
        set(value) {
            val same = accountPassword == value
            setSecret("account.${now.mode}", value)
            if (!same) update { copy(passwordSaved = false) }
        }

    /** The node on this phone has an account, but its password cannot be read any more, so the account stays locked after the next start. */
    val accountPasswordLost: Boolean
        get() = now.mode == Mode.Local && prefs.contains("secret.account.${now.mode}") && run { accountPassword; stored("account.${now.mode}") == null }

    /** Stored before asking the daemon to change to it, so a lost answer cannot lock the user out. */
    var nextAccountPassword: String?
        get() = secret("nextAccount.${now.mode}")
        set(value) = setSecret("nextAccount.${now.mode}", value)

    var remotePassword: String?
        get() = secret("remote")
        set(value) = setSecret("remote", value)

    /** Opens the onion address of the computer, if it asks for a key. See [haveno.mobile.core.client.Pairing]. */
    var remoteKey: String?
        get() = secret("remoteKey")
        set(value) = setSecret("remoteKey", value)

    /** "words|YYYY-MM-DD" until the account has been restored from it. */
    var pendingSeed: String?
        get() = secret("seed")
        set(value) = setSecret("seed", value)

    /** Password for the local daemon's API, so no other app on the device can use it. */
    val apiPassword: String get() = secret("api") ?: randomPassword().also { setSecret("api", it) }

    companion object {
        /** Where Orbot listens. */
        const val DEFAULT_PROXY = "127.0.0.1:9050"

        fun randomPassword(): String {
            val alphabet = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val random = SecureRandom()
            return (1..24).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        }
    }
}
