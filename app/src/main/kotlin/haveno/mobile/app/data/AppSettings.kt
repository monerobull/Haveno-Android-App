package haveno.mobile.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import haveno.mobile.app.BuildConfig
import haveno.mobile.core.network.Network
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What holds for the whole app: which networks there are, which one is in use, the language and the app lock. Everything else is in [Settings], per network. */
class AppSettings(private val context: Context) {
    data class State(val selected: Network?, val builtIn: List<Network>, val custom: List<Network>, val appLock: Boolean, val checkUpdates: Boolean, val language: Language,
        /** Version of the latest release of this app, as far as known. */
        val latestApp: String) {
        val networks get() = builtIn + custom
    }

    private val prefs: SharedPreferences = context.getSharedPreferences("app", Context.MODE_PRIVATE)
    private val _state: MutableStateFlow<State>
    val state: StateFlow<State> get() = _state
    val now: State get() = _state.value

    init {
        speak()
        val old = context.getSharedPreferences(FIRST_FILE, Context.MODE_PRIVATE)
        // someone who used the app when it knew only one network goes on with that one
        if (!prefs.contains(SELECTED) && builtIn.any { it.id == FIRST } && old.getString("mode", Mode.None.name) != Mode.None.name) prefs.edit(commit = true) {
            putString(SELECTED, FIRST); putBoolean(LOCK, old.getBoolean("appLock", false))
        }
        val custom = prefs.getStringSet(CUSTOM, emptySet())!!.mapNotNull { id -> prefs.getString("$CUSTOM.$id", null)?.let { runCatching { Network.read(it) }.getOrNull() } }.sortedBy { it.name.lowercase() }
        val current = builtIn.map { known ->
            // the app itself may bring a newer daemon than the one that was loaded with it before
            val loaded = prefs.getString("$UPDATE.${known.id}", null)?.let { runCatching { Network.read(it) }.getOrNull() }
            if (loaded != null && known.isOlderThan(loaded)) known.updated(loaded) else known
        }
        val selected = prefs.getString(SELECTED, null)
        _state = MutableStateFlow(State((current + custom).firstOrNull { it.id == selected }, current, custom, prefs.getBoolean(LOCK, false), prefs.getBoolean(CHECK, true), Tongue.now, prefs.getString(LATEST_APP, "")!!))
    }

    // all of this is written at once, so that after a crash the app opens the network whose node was running

    @Synchronized
    fun select(network: Network?) {
        prefs.edit(commit = true) { putString(SELECTED, network?.id.orEmpty()) }
        _state.value = now.copy(selected = network)
    }

    @Synchronized
    fun setAppLock(on: Boolean) {
        prefs.edit(commit = true) { putBoolean(LOCK, on) }
        _state.value = now.copy(appLock = on)
    }

    @Synchronized
    fun setCheckUpdates(on: Boolean) {
        prefs.edit(commit = true) { putBoolean(CHECK, on) }
        _state.value = now.copy(checkUpdates = on)
    }

    private fun speak() = Tongue.use(Language.entries.firstOrNull { it.tag == prefs.getString(LANGUAGE, null) }, context.resources.configuration.locales[0])

    @Synchronized
    fun setLanguage(language: Language) {
        prefs.edit(commit = true) { putString(LANGUAGE, language.tag) }
        phoneLanguageChanged()
    }

    /** Until the user picks a language, the app follows the phone. */
    @Synchronized
    fun phoneLanguageChanged() {
        speak()
        _state.value = now.copy(language = Tongue.now)
    }

    /** The last list of versions that work with this app. */
    val approvals: String get() = prefs.getString(APPROVALS, "")!!
    fun setApprovals(text: String) = prefs.edit { putString(APPROVALS, text) }

    /** When to look for a new version of the app again. Survives a restart, because in the background the app is started often. */
    var nextAppCheck: Long
        get() = prefs.getLong(NEXT_CHECK, 0)
        set(value) = prefs.edit { putLong(NEXT_CHECK, value) }

    @Synchronized
    fun setLatestApp(version: String) {
        prefs.edit { putString(LATEST_APP, version) }
        _state.value = now.copy(latestApp = version)
    }

    /** Keeps the newer daemon of a network. */
    @Synchronized
    fun update(network: Network) {
        if (network.custom) { put(network); return }
        prefs.edit(commit = true) { putString("$UPDATE.${network.id}", network.write()) }
        _state.value = now.copy(builtIn = now.builtIn.map { if (it.id == network.id) it.updated(network) else it }).let { new -> new.copy(selected = new.networks.firstOrNull { it.id == new.selected?.id }) }
    }

    /** Adds a network of the user, or replaces the one with the same id. */
    @Synchronized
    fun put(network: Network) {
        require(network.custom)
        val custom = (now.custom.filter { it.id != network.id } + network).sortedBy { it.name.lowercase() }
        prefs.edit(commit = true) { putString("$CUSTOM.${network.id}", network.write()); putStringSet(CUSTOM, custom.map { it.id }.toSet()) }
        _state.value = now.copy(custom = custom, selected = if (now.selected?.id == network.id) network else now.selected)
    }

    @Synchronized
    fun remove(network: Network) {
        require(network.custom && now.selected?.id != network.id)
        val custom = now.custom.filter { it.id != network.id }
        prefs.edit(commit = true) { putStringSet(CUSTOM, custom.map { it.id }.toSet()); remove("$CUSTOM.${network.id}") }
        context.deleteSharedPreferences(fileOf(network))
        _state.value = now.copy(custom = custom)
    }

    /** Name of the [Settings] of a network. */
    fun fileOf(network: Network) = if (network.id == FIRST) FIRST_FILE else "network-${network.id}"

    /** Everything of a network that is not a setting: wallet, daemon, saved trades. Wallets do not get moved around, so the first network keeps its old place. */
    fun folderOf(network: Network): File = if (network.id == FIRST) context.filesDir else File(context.filesDir, "networks/${network.id}")

    companion object {
        /** As they came with the app. */
        private val builtIn: List<Network> = BuildConfig.NETWORKS.map(Network::read)
        private const val FIRST = BuildConfig.FIRST_NETWORK
        private const val FIRST_FILE = "settings"
        private const val SELECTED = "selected"
        private const val CUSTOM = "custom"
        private const val LOCK = "appLock"
        private const val LANGUAGE = "language"
        private const val CHECK = "checkUpdates"
        private const val UPDATE = "update"
        private const val APPROVALS = "approvals"
        private const val LATEST_APP = "latestApp"
        private const val NEXT_CHECK = "nextAppCheck"
    }
}
