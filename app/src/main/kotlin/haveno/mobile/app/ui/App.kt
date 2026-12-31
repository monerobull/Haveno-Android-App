package haveno.mobile.app.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import haveno.mobile.app.Graph
import haveno.mobile.app.Hub
import haveno.mobile.app.MainActivity
import haveno.mobile.app.BuildConfig
import haveno.mobile.app.Place
import haveno.mobile.app.R
import haveno.mobile.app.data.Mode
import haveno.mobile.app.session.Link
import haveno.mobile.app.session.Op
import haveno.mobile.core.text.mark
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Bucket
import haveno.mobile.core.trade.ChatKind
import haveno.mobile.core.trade.LedgerState
import haveno.mobile.core.trade.Need

val LocalGraph = staticCompositionLocalOf<Graph> { error("no graph") }
val LocalNav = staticCompositionLocalOf<NavHostController> { error("no navigation") }

private enum class Tab(val route: String, val label: String, val icon: Int) {
    Offers("offers", mark("Offers"), R.drawable.ic_storefront_outline),
    Trades("trades", mark("Trades"), R.drawable.ic_swap_horizontal),
    Wallet("wallet", mark("Wallet"), R.drawable.ic_wallet_outline),
    More("more", mark("More"), R.drawable.ic_menu_outline),
}

/** Trades that wait for the user, including unread messages. This is the number on the Trades tab. */
fun LedgerState.attention(): Int = trades.values.count { needsMe(it.id) } + orphanDisputes.count { unread(it.tradeId) > 0 }

fun LedgerState.needsMe(id: String): Boolean {
    val record = trades[id] ?: return false
    return unread(id) > 0 || record.missingSince == null && record.bucket == Bucket.Open && record.view.need !in setOf(Need.Nothing, Need.Close)
}

@Composable
fun App(hub: Hub, requested: MutableState<String?>) {
    val settings by hub.settings.state.collectAsStateWithLifecycle()
    val place by hub.place.collectAsStateWithLifecycle()
    // pages without a Scaffold would write in black, also on a dark background
    CompositionLocalProvider(LocalContentColor provides palette.ink) { Box(Modifier.fillMaxSize().background(palette.ground)) {
        Gate(settings.appLock) {
            when (val now = place) {
                Place.Nowhere -> PickNetwork(hub)
                is Place.Leaving -> LeavingNetwork(now.graph.network)
                // nothing on screen, like an address or a half-written offer, may survive into another network
                // also after an update of the daemon, nothing of the old one may stay on the pages
                is Place.At -> key(now.graph.network) { CompositionLocalProvider(LocalGraph provides now.graph) { AtNetwork(now.graph, requested) } }
            }
            // a notification of the old network leads nowhere in the new one
            if (place !is Place.At) LaunchedEffect(requested.value) { requested.value = null }
        }
    } }
}

@Composable
private fun AtNetwork(graph: Graph, requested: MutableState<String?>) {
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    if (prefs.mode == Mode.None) Setup() else Main(requested)
}

/** Hides everything behind the phone's own lock, again after a minute in the background. */
@Composable
private fun Gate(on: Boolean, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var leftAt by remember { mutableLongStateOf(0L) }
    var problem by remember { mutableStateOf<String?>(null) }
    val activity = LocalContext.current as MainActivity
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { leftAt = android.os.SystemClock.elapsedRealtime() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { if (leftAt > 0 && android.os.SystemClock.elapsedRealtime() - leftAt > 60_000) open = false }
    if (!on || open) { content(); return }
    fun ask() = activity.authenticate(tr("Unlock to see your trades and wallet"), { problem = it }) { open = true }
    LaunchedEffect(Unit) { ask() }
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Glyph(R.drawable.ic_lock_closed_outline, null, size = 40.dp, tint = palette.accent)
        Text(tr("Locked"), style = MaterialTheme.typography.titleLarge)
        problem?.let { Body(it, color = palette.soft) }
        SideButton(tr("Unlock")) { ask() }
    }
}

@Composable
private fun Main(requested: MutableState<String?>) {
    val graph = LocalGraph.current
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val tab = Tab.entries.firstOrNull { it.route == route }

    LaunchedEffect(requested.value) {
        // other apps can start this activity too, so an unknown route must not crash it
        requested.value?.let { target -> try { if (!nav.popBackStack(target, inclusive = false)) nav.navigate(target) { launchSingleTop = true } } catch (_: IllegalArgumentException) {}; requested.value = null }
    }
    // while a trade or chat is on screen its notifications are pointless
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { graph.notifier.visibleRoute = null }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { announceVisible(graph, entry) }
    LaunchedEffect(entry) { announceVisible(graph, entry) }

    CompositionLocalProvider(LocalNav provides nav) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).then(if (tab != null) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier)) {
                NavHost(nav, Tab.Offers.route, Modifier.fillMaxSize(),
                    enterTransition = { if (isTabSwitch()) EnterTransition.None else fadeIn(tween(160)) },
                    exitTransition = { if (isTabSwitch()) ExitTransition.None else fadeOut(tween(100)) }) { destinations(nav) }
            }
            if (tab != null) {
                PasswordBar { nav.navigate("backup") }
                VersionBar { nav.navigate("connection") }
                LinkBar { nav.navigate("connection") }
                Tabs(tab, nav)
            }
        }
    }
}

private fun androidx.compose.animation.AnimatedContentTransitionScope<androidx.navigation.NavBackStackEntry>.isTabSwitch() =
    Tab.entries.any { it.route == initialState.destination.route } && Tab.entries.any { it.route == targetState.destination.route }

private fun announceVisible(graph: Graph, entry: androidx.navigation.NavBackStackEntry?) {
    val id = entry?.arguments?.getString("id")
    val visible = when (entry?.destination?.route) {
        "trade/{id}" -> "trade/$id"
        "chat/{id}/{kind}" -> "chat/$id/${entry.arguments?.getString("kind")}"
        "offers" -> "offers"
        else -> null
    }
    graph.notifier.visibleRoute = visible
    visible?.let(graph.notifier::cancel)
}

private fun NavGraphBuilder.destinations(nav: NavController) {
    fun arg(name: String) = navArgument(name) { type = NavType.StringType; nullable = true; defaultValue = null }
    composable("offers") { OffersScreen() }
    composable("trades") { TradesScreen() }
    composable("wallet") { WalletScreen() }
    composable("more") { MoreScreen() }
    composable("offer/{id}") { OfferScreen(it.arguments!!.getString("id")!!) }
    composable("make?clone={clone}&edit={edit}&side={side}", listOf(arg("clone"), arg("edit"), arg("side"))) {
        MakeOfferScreen(it.arguments?.getString("clone"), it.arguments?.getString("edit"), it.arguments?.getString("side"))
    }
    composable("trade/{id}") { TradeScreen(it.arguments!!.getString("id")!!) }
    composable("chat/{id}/{kind}") { ChatScreen(it.arguments!!.getString("id")!!, ChatKind.valueOf(it.arguments!!.getString("kind")!!)) }
    composable("receive") { ReceiveScreen() }
    composable("send") { SendScreen() }
    composable("tx/{hash}") { TransactionScreen(it.arguments!!.getString("hash")!!) }
    composable("seed") { SeedScreen() }
    composable("accounts") { AccountsScreen() }
    composable("account/{id}") { AccountScreen(it.arguments!!.getString("id")!!) }
    composable("newaccount?method={method}&currency={currency}", listOf(arg("method"), arg("currency"))) {
        NewAccountScreen(it.arguments?.getString("method"), it.arguments?.getString("currency"))
    }
    composable("market") { MarketScreen() }
    composable("nodes") { NodesScreen() }
    composable("backup") { BackupScreen() }
    composable("security") { SecurityScreen() }
    composable("connection") { ConnectionScreen() }
    composable("logs") { LogsScreen() }
    composable("about") { AboutScreen() }
    composable("network") { NetworkScreen() }
    composable("update") { UpdateScreen() }
}

@Composable
private fun Tabs(current: Tab, nav: NavController) {
    val ledger by LocalGraph.current.session.ledgerState.collectAsStateWithLifecycle()
    val attention = ledger.attention()
    NavigationBar(containerColor = palette.surface) {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == current,
                onClick = {
                    nav.navigate(tab.route) {
                        popUpTo(Tab.Offers.route) { saveState = true }
                        launchSingleTop = true; restoreState = true
                    }
                },
                icon = {
                    BadgedBox({ if (tab == Tab.Trades && attention > 0) Badge(containerColor = palette.accent, contentColor = palette.onAccent) { Text("$attention") } }) {
                        Glyph(tab.icon, null, tint = if (tab == current) palette.accent else palette.soft)
                    }
                },
                label = { Text(tr(tab.label)) },
                colors = NavigationBarItemDefaults.colors(selectedTextColor = palette.accent, unselectedTextColor = palette.soft, indicatorColor = palette.accentWash),
            )
        }
    }
}

/** Visible on every tab while the account is open but could not be opened again. */
@Composable
private fun PasswordBar(onClick: () -> Unit) {
    val lost by LocalGraph.current.session.passwordLost.collectAsStateWithLifecycle()
    if (lost) Bar(Mood.Bad, passwordLostTitle(), tr("After a restart your account would stay locked. Tap to see why."), onClick)
}

/** Visible on every tab until the user has put it away. The page behind it keeps the warning. */
@Composable
private fun VersionBar(onClick: () -> Unit) {
    val graph = LocalGraph.current
    val prefs by graph.settings.state.collectAsStateWithLifecycle()
    val strange = graph.strangeNode.collectAsStateWithLifecycle(null).value ?: return
    if (strange.version != prefs.versionAccepted) Bar(Mood.Warn, strangeNodeTitle(strange, prefs.desktop), tr("This app was made for Haveno {0}. Tap to see what that means.", BuildConfig.DAEMON_SUPPORTED), onClick)
}

@Composable
private fun Bar(mood: Mood, title: String, text: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().background(mood.wash).clickable(onClickLabel = tr("Show details"), onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = mood.ink)
            Text(text, style = MaterialTheme.typography.bodySmall, color = palette.ink)
        }
        Glyph(R.drawable.ic_chevron_forward, null, tint = mood.ink, size = 16.dp)
    }

/** Visible on every tab until the node is ready: what it is doing and how far it is. */
@Composable
private fun LinkBar(onClick: () -> Unit) {
    val link by LocalGraph.current.session.link.collectAsStateWithLifecycle()
    val now = link
    if (now is Link.Ready) return
    val mood = if (now is Link.Working) Mood.Accent else Mood.Warn
    Column(Modifier.fillMaxWidth().background(mood.wash).clickable(onClickLabel = tr("Show details"), onClick = onClick)) {
        if (now is Link.Working) Progress(now.progress)
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(now.title + (now as? Link.Working)?.progress?.let { " · ${(it * 100).toInt()}%" }.orEmpty(), style = MaterialTheme.typography.labelLarge, color = mood.ink)
                if (now.detail.isNotEmpty()) Text(now.detail, style = MaterialTheme.typography.bodySmall, color = palette.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Glyph(R.drawable.ic_chevron_forward, null, tint = mood.ink, size = 16.dp)
        }
    }
}

// Small conveniences used by all screens

@Composable
fun connected(): Boolean = LocalGraph.current.session.client.collectAsStateWithLifecycle().value != null

/** Whether the account, its password, backups and the Monero nodes are looked after on the user's computer. See [haveno.mobile.app.session.Session.desktop]. */
@Composable
fun onDesktop(): Boolean = LocalGraph.current.session.desktop.collectAsStateWithLifecycle().value

@Composable
fun operation(key: String): Op? = LocalGraph.current.session.operations.all.collectAsStateWithLifecycle().value[key]

/** Runs [then] once the operation is through, and forgets it. */
@Composable
fun OnDone(key: String, then: () -> Unit) {
    val operations = LocalGraph.current.session.operations
    val op = operation(key)
    LaunchedEffect(op) { if (op == Op.Done) { operations.clear(key); then() } }
}

/** For screens that show secrets: no screenshots, and nothing in the list of recent apps. */
@Composable
fun Secret() {
    val window = (LocalContext.current as MainActivity).window
    DisposableEffect(Unit) {
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
}
