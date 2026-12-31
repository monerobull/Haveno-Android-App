package haveno.mobile.app.session

import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import haveno.mobile.app.data.FileLedgerStore
import haveno.mobile.app.data.Mode
import haveno.mobile.app.data.Plan
import haveno.mobile.app.data.Prefs
import haveno.mobile.app.data.Settings
import haveno.mobile.app.data.Vault
import haveno.mobile.app.runtime.LocalBackend
import haveno.mobile.app.runtime.LogBook
import haveno.mobile.app.runtime.Tor
import haveno.mobile.app.ui.openTrades
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.Endpoint
import haveno.mobile.core.client.HavenoClient
import haveno.mobile.core.client.TradeSource
import haveno.mobile.core.network.Network
import haveno.mobile.core.text.Say
import haveno.mobile.core.text.say
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.LedgerState
import haveno.mobile.core.trade.SyncPace
import haveno.mobile.core.trade.TradeLedger
import haveno.mobile.core.trade.TradeSync
import haveno.proto.grpc.GetTradesRequest
import haveno.proto.grpc.OfferInfo
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How the app stands with the daemon, in words for the user. */
sealed interface Link {
    val title: String
    val detail: String

    data object Off : Link { override val title get() = tr("Haveno is stopped"); override val detail get() = tr("Your offers are offline and trades do not move on.") }
    /** On its way without the user's help. [progress] is null if unknown. */
    data class Working(private val what: Say, private val more: Say, val progress: Float? = null) : Link { override val title get() = what.toString(); override val detail get() = more.toString() }
    data object Ready : Link { override val title get() = tr("Connected"); override val detail = "" }
    /** The app keeps trying, but the user may have to do something. */
    data class Problem(private val what: Say, private val more: Say) : Link { override val title get() = what.toString(); override val detail get() = more.toString() }
    data class NeedsPassword(val wrong: Boolean) : Link { override val title get() = tr("Password needed"); override val detail get() = tr("Your Haveno account is locked.") }
    data class NeedsAccount(val problem: String?) : Link { override val title get() = tr("No account yet"); override val detail get() = problem ?: tr("This node has no Haveno account.") }
}

/** The app's connection to one network's daemon and everything known through it. Lives until the user turns to another network. */
@OptIn(ExperimentalCoroutinesApi::class)
class Session(
    private val network: Network,
    /** Belongs to this network alone. */
    private val folder: File,
    private val scope: CoroutineScope,
    private val settings: Settings,
    private val vault: Vault,
    private val backend: LocalBackend,
    private val notifier: Notifier,
    private val log: LogBook,
    private val foreground: StateFlow<Boolean>,
    private val tor: Tor,
) {
    private val _link = MutableStateFlow<Link>(Link.Off)
    val link: StateFlow<Link> = _link

    /** Set once the account is open, so calls make sense. */
    private val _client = MutableStateFlow<HavenoClient?>(null)
    val client: StateFlow<HavenoClient?> = _client

    private val _route = MutableStateFlow<Endpoint?>(null)
    /** The daemon the app is connected to right now, which includes the proxy that leads there. */
    val route: StateFlow<Endpoint?> = _route

    private val _nodeVersion = MutableStateFlow<String?>(null)
    /** What Haveno on the user's computer said last. Null for the one on this phone, whose version the app chooses itself. */
    val nodeVersion: StateFlow<String?> = _nodeVersion

    /**
     * The other side is Haveno on the user's computer, which keeps the account, its password, backups and the Monero nodes to itself.
     * The user says so when connecting, and the answer of the other side corrects it.
     */
    val desktop: StateFlow<Boolean> = settings.state.map { it.mode == Mode.Remote && it.desktop }.stateIn(scope, SharingStarted.Eagerly, settings.now.run { mode == Mode.Remote && desktop })

    private val ledger = MutableStateFlow<TradeLedger?>(null)
    val ledgerState: StateFlow<LedgerState> = ledger.flatMapLatest { it?.state ?: flowOf(LedgerState()) }.stateIn(scope, SharingStarted.Eagerly, LedgerState())
    @Volatile private var sync: TradeSync? = null

    private val _tradingHalted = MutableStateFlow(false)
    /** Known only after the daemon refused something for that reason, and until it lists offers again: it hides all of them meanwhile. */
    val tradingHalted: StateFlow<Boolean> = _tradingHalted

    private val _passwordLost = MutableStateFlow(false)
    /** The account is open, but the app could not open it again. See [Settings.accountPasswordLost]. */
    val passwordLost: StateFlow<Boolean> = _passwordLost

    val operations = Operations(scope, { if (it.tradingHalted) _tradingHalted.value = true }) { refreshAll() }

    private fun <T> feed(front: Duration, back: Duration = 5.minutes, read: suspend HavenoClient.() -> T) =
        Feed(scope, _client, { (if (foreground.value) front else back) * (if (settings.now.mode == Mode.Remote) 2 else 1) }, read)

    val offers = feed(15.seconds) { offers().also { if (it.isNotEmpty()) _tradingHalted.value = false } }
    val myOffers = feed(15.seconds, 2.minutes) {
        // while the daemon starts, its list may be incomplete
        val complete = _link.value == Link.Ready
        myOffers().also { if (complete) ledger.value?.sawOffers(it) }
    }
    val prices = feed(1.minutes) { marketPrices() }
    val accounts = feed(5.minutes) { paymentAccounts() }
    val balances = feed(15.seconds) { balances() }
    val transactions = feed(30.seconds) { transactions() }
    val statistics = feed(10.minutes) { tradeStatistics() }

    /** Of the private offer that was just published, until its page has shown it. */
    val newPassphrase = MutableStateFlow<String?>(null)
    val nodes = feed(20.seconds) { Nodes(moneroNodes(), currentMoneroNode()?.url, autoSwitch()) }
    val alert = feed(5.minutes) { alert() }
    private val feeds = listOf(offers, myOffers, prices, accounts, balances, transactions, statistics, nodes, alert)

    val activeOffers: Flow<Int> = myOffers.state.map { loaded -> loaded.value.orEmpty().count { it.isActive } }.distinctUntilChanged()

    private val retry = Channel<Unit>(Channel.CONFLATED)
    private val passwords = Channel<String>(Channel.CONFLATED)
    /** Counts up when the user has paired again, because a new password alone does not show in the settings. */
    private val pairings = MutableStateFlow(0)
    /** How many periodic checks are running. */
    private val checks = MutableStateFlow(0)

    /** The app's own Tor stays connected also while the app is closed, because a trade is open, an instant offer waits or the user wants it always. Kept in the settings for the next start. */
    val stays: StateFlow<Boolean> = settings.state.map { it.staysConnected }.stateIn(scope, SharingStarted.Eagerly, settings.now.staysConnected)

    /** Whether anything needs the app's own Tor now. After the user has left the app it goes on for a moment, because many come right back. */
    private val torNeeded: Flow<Boolean> = combine(
        foreground.transformLatest { if (!it) delay(1.minutes); emit(it) }.onStart { emit(foreground.value) },
        checks, stays, operations.all,
    ) { open, checks, stays, running -> open || checks > 0 || stays || running.values.any { it is Op.Running } }.distinctUntilChanged()

    fun start() {
        // read even when no screen shows them, because the ledger watches for offers that disappear
        scope.launch { myOffers.state.collect { } }
        scope.launch {
            combine(ledgerState, link) { ledger, link -> if (link == Link.Ready && ledger.complete) ledger.openTrades() > 0 || ledger.instantOffers() > 0 else null }.collect { busy ->
                val now = settings.now
                if (busy == null || now.mode != Mode.Remote) return@collect
                val with = if (busy) now.remoteUrl else ""
                if (now.stayWith != with) settings.update { copy(stayWith = with) }
            }
        }
        scope.launch {
            combine(settings.state.map { Triple(it.mode, it.remoteUrl, it.proxy.takeIf { _ -> !it.ownTor }) }.distinctUntilChanged(), pairings) { way, _ -> way }.collectLatest { (mode, url, proxy) ->
                _client.value = null
                _nodeVersion.value = null
                feeds.forEach { it.reset() }
                _tradingHalted.value = false
                ledger.value = null
                when (mode) {
                    Mode.None -> _link.value = Link.Off
                    Mode.Local -> runLocal()
                    Mode.Remote -> runRemote(url, proxy)
                }
            }
        }
    }

    // Before an answer from the daemon, the saved trades are already on screen.
    private suspend fun openLedger(endpointId: String): TradeLedger {
        val source = object : TradeSource {
            private fun now() = _client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "Not connected")
            override suspend fun isAppInitialized() = now().isAppInitialized()
            override suspend fun trades(category: GetTradesRequest.Category) = now().trades(category)
            override suspend fun trade(id: String) = now().trade(id)
            override suspend fun disputes() = now().disputes()
            override suspend fun tradeChat(tradeId: String) = now().tradeChat(tradeId)
            override fun notifications() = flow { emitAll(now().notifications()) }
        }
        lateinit var created: TradeLedger
        created = TradeLedger(endpointId, source, FileLedgerStore(File(folder, "ledger"), endpointId, vault), onEvents = { events ->
            // the events are about a state that is being committed right now, so look it up a moment later
            scope.launch { delay(100); notifier.show(events, created.state.value) }
        })
        created.load()
        sync = TradeSync(source, created, { pace() }) {
            when (it.type) {
                haveno.proto.grpc.NotificationMessage.NotificationType.TRADE_UPDATE -> { balances.refresh(); myOffers.refresh() }
                haveno.proto.grpc.NotificationMessage.NotificationType.ALERT -> { alert.refresh(); if (!it.alert.isUpdateInfo) notifier.showNetworkMessage(it.alert, network.id) }
                else -> {}
            }
        }
        ledger.value = created
        return created
    }

    private fun pace() = when {
        !foreground.value -> SyncPace.Background
        settings.now.mode == Mode.Remote -> SyncPace.RemoteForeground
        else -> SyncPace.Foreground
    }

    private suspend fun runLocal() {
        val endpoint = backend.endpoint
        openLedger(endpoint.id)
        backend.state.collectLatest { state ->
            when (state) {
                LocalBackend.State.Stopped -> _link.value = Link.Off
                is LocalBackend.State.Downloading -> _link.value = Link.Working(
                    say("Downloading Haveno"), say("{0} of {1} MB. This happens once.", state.done / 1_000_000, state.total / 1_000_000), state.done.toFloat() / state.total)
                LocalBackend.State.Unpacking -> _link.value = Link.Working(say("Unpacking"), say("This takes a minute or two."))
                is LocalBackend.State.Tor -> _link.value =
                    if (state.problem != null && state.percent < 100) Link.Problem(say("Connecting to Tor: {0}%", state.percent), state.problem)
                    else Link.Working(say("Connecting to Tor"), say("Tor hides your location from other traders."), state.percent / 100f)
                LocalBackend.State.Daemon -> stayConnected(endpoint)
                LocalBackend.State.Stopping -> _link.value = Link.Working(say("Stopping Haveno"), say("Saving your data. Please wait."))
                is LocalBackend.State.Failed -> _link.value = Link.Problem(say("Haveno could not start"), Say(state.message))
            }
        }
    }

    /** [proxy] is null for the app's own Tor. */
    private suspend fun runRemote(url: String, proxy: String?) {
        val endpoint = Endpoint.parseRemoteUrl(url).map { parsed ->
            Endpoint.Remote(parsed, settings.remotePassword.orEmpty(), proxy?.let(::proxyAddress))
        }.getOrElse { _link.value = Link.Problem(if (settings.now.desktop) say("Check the address of your computer") else say("Check the node address"), Say(it.message.orEmpty())); return }
        openLedger(endpoint.id)
        if (proxy != null) stayConnected(endpoint) else throughOwnTor(endpoint)
    }

    /** Connects through the Tor in the app, whenever something needs it and the phone has internet. */
    private suspend fun throughOwnTor(endpoint: Endpoint.Remote) {
        val starting = Link.Working(say("Starting Tor"), say("The first time this can take a minute."))
        combine(torNeeded, tor.internet) { needed, internet -> needed to internet }.distinctUntilChanged().collectLatest { (needed, internet) ->
            _link.value = if (internet == null) Link.Problem(say("No internet connection"), say("The app connects as soon as your phone is online again.")) else starting
            if (!needed || internet == null) return@collectLatest
            while (true) {
                try {
                    tor.online(endpoint.url.host, settings.remoteKey, { percent, waited ->
                        _link.value = if (waited < 1.minutes) starting.copy(progress = percent / 100f)
                            else Link.Problem(say("Tor does not get through"), say("The app keeps trying. If your internet provider blocks Tor, use Orbot, which has ways around that. You can choose it under More, Connection."))
                    }) { port -> stayConnected(endpoint.copy(proxy = InetSocketAddress("127.0.0.1", port))) }
                } catch (e: IOException) {
                    _link.value = Link.Problem(say("Tor stopped"), say("The app starts it again."))
                } finally {
                    // whoever waits for the connection must not take the old one for a new one
                    if (_link.value == Link.Ready) _link.value = starting
                }
                withTimeoutOrNull(10.seconds) { retry.receive() }
            }
        }
    }

    private suspend fun stayConnected(endpoint: Endpoint) {
        val remote = endpoint is Endpoint.Remote
        while (true) {
            var refused = false
            val client = HavenoClient.connect(endpoint)
            try {
                _link.value = if (remote) Link.Working(if (settings.now.desktop) say("Connecting to your computer") else say("Connecting to your node"), say("Over Tor this can take a minute.")) else Link.Working(say("Starting Haveno"), say("This takes a minute."))
                greet(client, remote)
                openAccount(client)
                checkPassword()
                _client.value = client
                coroutineScope {
                    val syncing = launch { sync!!.run() }
                    if (remote) launch { client.isDesktop()?.let { if (it != settings.now.desktop) settings.update { copy(desktop = it) } } }
                    awaitStarted(client)
                    _link.value = Link.Ready
                    _route.value = endpoint
                    refreshAll()
                    log.add("app", "Ready")
                    watch(client, remote)
                    syncing.cancel()
                }
            } catch (t: Throwable) {
                val error = DaemonError.from(t)
                log.add("app", "Connection: ${error.kind} ${error.message}")
                refused = error.kind == DaemonError.Kind.WrongPassword
                _link.value = Link.Problem(if (!remote) say("Haveno does not answer") else if (settings.now.desktop) say("Cannot reach your computer") else say("Cannot reach your node"), when {
                    remote && !settings.now.desktop && error.kind == DaemonError.Kind.WrongPassword -> say("The node refused the password. Check it under More, Connection.")
                    remote && settings.now.ownTor && error.outcomeUnknown -> if (settings.now.desktop) say("Is Haveno running there with mobile access on? If you made a new code, scan it under More, Connection. The app keeps trying.") else say("Is the node running? The app keeps trying.")
                    remote && !settings.now.desktop && error.outcomeUnknown -> say("Is the node running, and Orbot connected? The app keeps trying.")
                    error.kind == DaemonError.Kind.WrongPassword -> say("Your computer refused the password. Scan the code again under More, Connection.")
                    remote && error.outcomeUnknown -> say("Is Haveno running there with mobile access on, and is Orbot connected? If you made a new code, scan it under More, Connection. If the code has an authorization key, Orbot needs it too. The app keeps trying.")
                    else -> Say(error.friendly())
                })
            } finally {
                _client.value = null
                _route.value = null
                client.close()
            }
            // after five wrong passwords in a minute Haveno refuses the right one too
            withTimeoutOrNull(if (foreground.value && !refused) 5.seconds else 1.minutes) { retry.receive() }
        }
    }

    private suspend fun greet(client: HavenoClient, remote: Boolean) {
        val patience = System.currentTimeMillis() + if (remote) 0 else 4 * 60_000
        while (true) {
            try {
                val version = client.version()
                log.add("app", "Daemon version $version")
                if (remote) _nodeVersion.value = version
                return
            } catch (t: Throwable) {
                val error = DaemonError.from(t)
                if (!error.outcomeUnknown || System.currentTimeMillis() > patience) throw error
                delay(2.seconds)
            }
        }
    }

    private suspend fun openAccount(client: HavenoClient) {
        var problem: String? = null
        while (!client.accountExists()) {
            // the password is stored first: if the answer gets lost, the account still opens next time
            when (settings.now.plan) {
                Plan.Create -> {
                    _link.value = Link.Working(say("Creating your wallet"), say("This takes a moment."))
                    client.createAccount(passwordForNewAccount())
                }
                Plan.Seed -> {
                    _link.value = Link.Working(say("Restoring your wallet"), say("This takes a moment."))
                    val (words, date) = settings.pendingSeed.orEmpty().split('|').let { it[0] to it.getOrNull(1)?.ifBlank { null } }
                    try {
                        client.createAccountFromSeed(passwordForNewAccount(), words, null, date)
                    } catch (e: DaemonError) {
                        if (e.kind != DaemonError.Kind.Rejected) throw e
                        settings.update { copy(plan = Plan.None) }
                        settings.pendingSeed = null
                        problem = e.friendly()
                        log.add("app", "Seed rejected: ${e.message}")
                    }
                }
                Plan.Backup -> {
                    val zip = backupToRestore
                    client.restoreAccount(zip.inputStream(), zip.length()) { sent ->
                        _link.value = Link.Working(say("Restoring your backup"), say("Do not close the app."), sent.toFloat() / zip.length())
                    }
                    settings.update { copy(plan = Plan.None) }
                    zip.delete()
                    // the daemon now restarts itself
                    throw DaemonError(DaemonError.Kind.Unreachable, "Restarting after restoring the backup")
                }
                Plan.None -> {
                    _link.value = Link.NeedsAccount(problem)
                    settings.state.first { it.plan != Plan.None }
                }
            }
        }
        if (settings.now.plan != Plan.None) settings.update { copy(plan = Plan.None) }
        settings.pendingSeed = null

        val known = listOfNotNull(settings.accountPassword, settings.nextAccountPassword, LEGACY_PASSWORD)
        var candidates = known
        while (!client.isAccountOpen()) {
            for (password in candidates) {
                try {
                    client.openAccount(password)
                    settings.accountPassword = password
                    settings.nextAccountPassword = null
                    break
                } catch (e: DaemonError) {
                    if (e.kind != DaemonError.Kind.Rejected) throw e
                    log.add("app", "Opening the account: ${e.message}")
                }
            }
            if (client.isAccountOpen()) break
            _link.value = Link.NeedsPassword(wrong = candidates !== known)
            candidates = listOf(passwords.receive())
            _link.value = Link.Working(say("Opening your account"), Say(""))
        }
    }

    /** Finds out while the account is still open, because after a restart it is too late to write down the seed words. */
    private suspend fun checkPassword() {
        var lost = settings.accountPasswordLost
        // the phone's key store sometimes only fails for a moment
        if (lost) { delay(1.seconds); lost = settings.accountPasswordLost }
        if (lost && !_passwordLost.value) { log.add("app", "The stored account password cannot be read"); notifier.showPasswordLost() }
        _passwordLost.value = lost
    }

    private fun passwordForNewAccount() = settings.accountPassword ?: Settings.randomPassword().also { settings.accountPassword = it }

    /** The API works long before the daemon takes part in trades. Say what it is doing meanwhile. */
    private suspend fun awaitStarted(client: HavenoClient) {
        var from: Long? = null
        var last = 0L
        var movedAt = SystemClock.elapsedRealtime()
        val local = settings.now.mode == Mode.Local
        val before = TrafficStats.getUidRxBytes(Process.myUid())
        val traffic = ArrayDeque<Long>()
        while (!client.isAppInitialized()) {
            val height = try { client.walletHeight() } catch (t: Throwable) { DaemonError.from(t); null }
            val now = height?.height ?: 0
            val target = height?.targetHeight ?: 0
            if (now != last) { last = now; movedAt = SystemClock.elapsedRealtime() }
            // A new wallet first loads about 75 MB in one piece, without any progress from the daemon, which even gives up and starts over
            // after 35 to 180 seconds. The traffic of this app tells whether something is still coming in.
            val received = if (local) TrafficStats.getUidRxBytes(Process.myUid()) else 0
            traffic.addLast(received)
            if (traffic.size > 10) traffic.removeFirst()
            val flowing = received - traffic.first() > 200_000
            val quiet = SystemClock.elapsedRealtime() - movedAt > (if (flowing) 15_000 else 75_000)
            _link.value = when {
                quiet && flowing -> // also with the full height reported, which the daemon does before it has loaded anything
                    Link.Working(say("Loading from a Monero node"), say("{0} MB so far. This usually takes about 75 MB, more if the node is slow and Haveno has to start over with another one.", (received - before) / 1_000_000))
                quiet && (now == 0L || target == 0L || now < target - 1) ->
                    Link.Working(say("Waiting for a Monero node"),
                        if (local && settings.now.moneroOverTor) say("Over Tor this is slow. If it does not end, turn off \"Always use Tor\" under Monero nodes and restart Haveno.")
                        else if (desktop.value) say("The current one does not answer. Haveno tries others by itself, or choose one on your computer.")
                        else say("The current one does not answer. Haveno tries others by itself, or choose one under Monero nodes."))
                now == 0L || target == 0L -> Link.Working(say("Connecting to the network"), say("Finding other Haveno nodes and a Monero node."))
                now < target - 1 -> {
                    val first = from ?: now.also { from = it }
                    Link.Working(say("Updating your wallet"), say("{0} blocks to go", "%,d".format(target - now)), ((now - first).toFloat() / (target - first)).coerceIn(0f, 1f))
                }
                else -> Link.Working(say("Almost ready"), say("Getting offers and checking your trades. This can take a few minutes."))
            }
            delay(2.seconds)
        }
    }

    /** Returns by throwing once the daemon is gone. */
    private suspend fun watch(client: HavenoClient, remote: Boolean) {
        var misses = 0
        while (true) {
            withTimeoutOrNull(if (remote || !foreground.value) 1.minutes else 15.seconds) { retry.receive() }
            checkPassword()
            try {
                client.version()
                misses = 0
            } catch (t: Throwable) {
                val error = DaemonError.from(t)
                if (error.kind == DaemonError.Kind.RateLimited) continue
                if (++misses >= 2) throw error
            }
        }
    }

    fun refreshAll() { sync?.poke(full = true); feeds.forEach { it.refresh() } }

    /** Try again now instead of waiting. */
    fun retryNow() { retry.trySend(Unit); if (settings.now.mode == Mode.Local) scope.launch { backend.start() } }

    /** Connects anew after the address or the password was changed. */
    fun pairedAgain() = pairings.update { it + 1 }

    fun submitPassword(password: String) { passwords.trySend(password) }

    fun ledger(): TradeLedger? = ledger.value

    /** For the periodic check in remote mode: true once trades and offers have been read. */
    suspend fun checkOnce(limit: Duration): Boolean {
        val since = SystemClock.elapsedRealtime()
        checks.update { it + 1 }
        try {
            return look(limit).also { log.add("app", "Looked for news in ${SystemClock.elapsedRealtime() - since} ms: ${if (it) "done" else "no answer"}") }
        } finally { checks.update { it - 1 } }
    }

    private suspend fun look(limit: Duration): Boolean = withTimeoutOrNull(limit) {
        retry.trySend(Unit)
        link.first { it == Link.Ready }
        suspend fun readOffers() {
            try { _client.value?.let { ledger.value?.sawOffers(it.myOffers()) } } catch (t: Throwable) { log.add("app", "Offers: ${DaemonError.from(t).message}") }
        }
        // An offer only counts as lost if the trades, read after it was missed, do not explain it. The process may be gone before the next check.
        readOffers()
        val since = System.currentTimeMillis()
        sync?.poke(full = true)
        ledgerState.first { (it.updatedAt ?: 0) >= since }
        readOffers()
        delay(500)
        true
    } ?: false

    val backupToRestore: File get() = File(folder.apply { mkdirs() }, "restore.zip")

    companion object {
        /** The legacy app used this for every account, so its backups open without asking. */
        const val LEGACY_PASSWORD = "haveno0000"

        fun proxyAddress(text: String): InetSocketAddress? {
            val host = text.substringBeforeLast(':').ifBlank { return null }
            val port = text.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            // SOCKS resolves the onion name itself, so only the proxy's own address is looked up
            return InetSocketAddress(host, port)
        }
    }
}

/** Offers of the user for instant crypto trades that can be taken right now. Such a trade has to be done within an hour. */
fun LedgerState.instantOffers() = offers.values.count { it.paymentMethodId == "BLOCK_CHAINS_INSTANT" && it.isActive }

val OfferInfo.isActive get() = state == "AVAILABLE" || state == "PENDING"

private val Prefs.staysConnected get() = mode == Mode.Remote && ownTor && remoteUrl.isNotEmpty() && (alwaysConnected || stayWith == remoteUrl)

data class Nodes(val all: List<haveno.proto.grpc.UrlConnection>, val current: String?, val autoSwitch: Boolean)
