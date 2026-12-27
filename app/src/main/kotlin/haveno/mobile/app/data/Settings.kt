package haveno.mobile.app.data

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Mode { None, Local, Remote }

/** What still has to happen with a new installation once the daemon answers. */
enum class Plan { None, Create, Seed, Backup }

data class Prefs(
    val mode: Mode,
    val plan: Plan,
    val remoteUrl: String,
    /** host:port of the Tor SOCKS proxy for a remote node, or empty for a direct connection. */
    val proxy: String,
    /** Local mode: whether the node should be running, also after a reboot. */
    val keepRunning: Boolean,
    val appLock: Boolean,
    val currency: String,
    /** Whether the user confirmed having written down the seed. */
    val seedSaved: Boolean,
    val sizeAccepted: Boolean,
    /** Local mode: reach Monero nodes only through Tor, also while the wallet catches up. Slower. */
    val moneroOverTor: Boolean,
    /** Signature of the last message from the network that the user has put away. */
    val messageRead: String,
)

class Settings(context: Context, private val vault: Vault) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Prefs> = _state
    val now: Prefs get() = _state.value

    private fun read() = Prefs(
        mode = enum("mode", Mode.None),
        plan = enum("plan", Plan.None),
        remoteUrl = prefs.getString("remoteUrl", "")!!,
        proxy = prefs.getString("proxy", DEFAULT_PROXY)!!,
        keepRunning = prefs.getBoolean("keepRunning", true),
        appLock = prefs.getBoolean("appLock", false),
        currency = prefs.getString("currency", "")!!,
        seedSaved = prefs.getBoolean("seedSaved", false),
        sizeAccepted = prefs.getBoolean("sizeAccepted", false),
        moneroOverTor = prefs.getBoolean("moneroOverTor", false),
        messageRead = prefs.getString("messageRead", "")!!,
    )

    private inline fun <reified T : Enum<T>> enum(key: String, default: T): T =
        prefs.getString(key, null)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

    @Synchronized
    fun update(change: Prefs.() -> Prefs) {
        val new = _state.value.change()
        // written at once: a lost "plan" or "mode" after a crash would leave the app and the daemon disagreeing
        prefs.edit(commit = true) {
            putString("mode", new.mode.name); putString("plan", new.plan.name)
            putString("remoteUrl", new.remoteUrl); putString("proxy", new.proxy)
            putBoolean("keepRunning", new.keepRunning); putBoolean("appLock", new.appLock)
            putString("currency", new.currency); putBoolean("seedSaved", new.seedSaved)
            putBoolean("sizeAccepted", new.sizeAccepted)
            putBoolean("moneroOverTor", new.moneroOverTor); putString("messageRead", new.messageRead)
        }
        _state.value = new
    }

    private fun secret(name: String): String? =
        prefs.getString("secret.$name", null)?.let { vault.decrypt(Base64.decode(it, Base64.NO_WRAP)) }?.decodeToString()

    private fun setSecret(name: String, value: String?) = prefs.edit(commit = true) {
        if (value == null) remove("secret.$name")
        else putString("secret.$name", Base64.encodeToString(vault.encrypt(value.toByteArray()), Base64.NO_WRAP))
    }

    /** Opens the Haveno account of the current mode. Generated unless the user chose one. */
    var accountPassword: String?
        get() = secret("account.${now.mode}")
        set(value) = setSecret("account.${now.mode}", value)

    /** Stored before asking the daemon to change to it, so a lost answer cannot lock the user out. */
    var nextAccountPassword: String?
        get() = secret("nextAccount.${now.mode}")
        set(value) = setSecret("nextAccount.${now.mode}", value)

    var remotePassword: String?
        get() = secret("remote")
        set(value) = setSecret("remote", value)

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
