package haveno.mobile.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import haveno.mobile.app.R
import haveno.mobile.app.session.Op
import haveno.mobile.app.session.friendly
import haveno.mobile.core.account.PayloadFields
import haveno.mobile.core.account.PaymentForm
import haveno.mobile.core.client.DaemonError
import kotlinx.coroutines.launch
import protobuf.PaymentAccountFormField
import protobuf.PaymentAccountFormField.Component
import protobuf.PaymentAccountFormField.FieldId
import protobuf.PaymentMethod

@Composable
fun AccountsScreen() {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val accounts by session.accounts.state.collectAsStateWithLifecycle()
    ListPage("Payment accounts", { nav.popBackStack() }, bottom = { MainButton("Add account", enabled = connected()) { nav.navigate("newaccount") } }) {
        item { Freshness(accounts, connected(), "Your accounts") }
        item { Body("Where you pay from and get paid to. Kept on your node and shown to the other trader only once a trade starts.", color = palette.soft) }
        val list = accounts.value.orEmpty()
        if (list.isNotEmpty()) item {
            Group { list.sortedBy { it.accountName.lowercase() }.forEachIndexed { i, a ->
                if (i > 0) Line()
                LinkRow(R.drawable.ic_card_outline, a.accountName, methodName(a.paymentMethod.id) + ", " + a.tradeCurrenciesList.joinToString(" ") { it.code }.take(70)) { nav.navigate("account/${a.id}") }
            } }
        } else if (accounts.value != null) item { Empty("No accounts yet", "Add a bank account, payment app or crypto address to start trading.") }
    }
}

@Composable
fun AccountScreen(id: String) {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val accounts by session.accounts.state.collectAsStateWithLifecycle()
    val account = accounts.value?.firstOrNull { it.id == id }
    var deleting by remember { mutableStateOf(false) }
    val key = "account/$id"; val op = operation(key)
    OnDone(key) { nav.popBackStack() }
    ScrollPage(account?.accountName ?: "Account", { nav.popBackStack() }) {
        if (account == null) { Freshness(accounts, connected(), "Account"); return@ScrollPage }
        OpNotice(op) { session.operations.clear(key) }
        Panel {
            Fact("Method", methodName(account.paymentMethod.id))
            Fact("Currencies", account.tradeCurrenciesList.joinToString(", ") { it.code })
            if (account.paymentMethod.maxTradeLimit > 0) Fact("Most per trade", xmr(account.paymentMethod.maxTradeLimit))
            if (account.paymentMethod.maxTradePeriod > 0) Fact("Time to finish a trade", (account.paymentMethod.maxTradePeriod / 3_600_000).let { if (it >= 48) "${it / 24} days" else "$it hours" })
            Fact("Added", dateTime(account.creationDate))
        }
        Panel { Text("What the other trader sees", style = MaterialTheme.typography.titleMedium); PayloadFields.of(account.paymentAccountPayload).forEach { Fact(it.label, it.value, copy = true) } }
        Group { LinkRow(R.drawable.ic_trash_outline, "Delete account", "An account's age builds trust, and deleting it loses that", mood = Mood.Bad) { if (op !is Op.Running) deleting = true } }
    }
    if (deleting) Confirm("Delete ${account?.accountName}?", "Its age and any verification are lost, even if you add the same details again later. Accounts used in open offers or trades cannot be deleted.", "Delete", { deleting = false }, danger = true) {
        session.operations.start(key, "Deleting") { (session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "")).deletePaymentAccount(id) }
    }
}

@Composable
fun NewAccountScreen(methodId: String?, currency: String?) {
    var chosen by rememberSaveable { mutableStateOf(methodId) }
    if (chosen == null) MethodList { chosen = it } else AccountForm(chosen!!, currency) { if (methodId == null) chosen = null else it() }
}

@Composable
private fun MethodList(onPick: (String) -> Unit) {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val client by session.client.collectAsStateWithLifecycle()
    var methods by remember { mutableStateOf<List<PaymentMethod>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(client) { client?.let { runCatching { it.paymentMethods() }.fold({ methods = it; problem = null }, { e -> problem = DaemonError.from(e).friendly() }) } }
    val shown = methods.orEmpty().map { it to methodName(it.id) }.filter { (method, name) -> query.isBlank() || name.contains(query.trim(), true) || method.supportedAssetCodesList.any { it.equals(query.trim(), true) } }.sortedBy { it.second.lowercase() }
    ListPage("Add account", { nav.popBackStack() }) {
        item { Entry(query, { query = it }, "Search by name or currency") }
        problem?.let { item { Notice(it, Mood.Bad) } }
        if (methods == null && problem == null) item { Empty("Loading payment methods", if (client == null) "Haveno is still connecting." else "One moment.") }
        if (query.isBlank() && methods != null) item { Group { LinkRow(R.drawable.ic_link_outline, "Cryptocurrency", "Bitcoin, Ethereum, USDT and others") { onPick(CRYPTO) } } }
        val rest = shown.filter { it.first.id != CRYPTO }
        if (rest.isNotEmpty()) item {
            Group { rest.forEachIndexed { i, (method, name) ->
                if (i > 0) Line()
                val codes = method.supportedAssetCodesList
                LinkRow(R.drawable.ic_card_outline, name, if (codes.size > 6) "${codes.take(5).joinToString(" ")} and ${codes.size - 5} more" else codes.joinToString(" ")) { onPick(method.id) }
            } }
        } else if (methods != null && query.isNotBlank()) item { Empty("Nothing found", "Try the name of the service or a currency such as EUR.") }
    }
}

@Composable
private fun AccountForm(methodId: String, currency: String?, onBack: (() -> Unit) -> Unit) {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val client by session.client.collectAsStateWithLifecycle()
    var form by remember { mutableStateOf<PaymentForm?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<PaymentAccountFormField?>(null) }
    val key = "newaccount/$methodId"; val op = operation(key)
    val busy = op is Op.Running
    OnDone(key) { nav.popBackStack() }
    LaunchedEffect(client) {
        if (form == null) client?.let { runCatching { it.paymentAccountForm(methodId) }.fold({ template ->
            var fresh = PaymentForm.from(template)
            val currencies = template.fieldsList.firstOrNull { it.id == FieldId.TRADE_CURRENCIES }
            if (currency != null && currencies != null && currencies.supportedCurrenciesList.any { it.code == currency }) fresh = fresh.with(FieldId.TRADE_CURRENCIES, currency)
            form = fresh; problem = null
        }, { e -> problem = DaemonError.from(e).friendly() }) }
    }
    val now = form
    val name = methodName(methodId)
    fun check(field: PaymentAccountFormField) {
        val current = form ?: return
        val value = current.value(field.id)
        if (value.isBlank()) return
        scope.launch {
            val error = runCatching { client?.validateField(current.toProto(), field.id, value.trim()) }.getOrNull()
            // the user may have typed on while the daemon was checking
            if (form?.value(field.id) == value) form = form?.withError(field.id, error?.let { DaemonError(DaemonError.Kind.Rejected, it).friendly() })
        }
    }
    ScrollPage(name, { onBack { nav.popBackStack() } }, bottom = {
        val missing = now?.missing.orEmpty().filter { it.id != FieldId.ACCOUNT_NAME }
        if (now != null && missing.isNotEmpty() && now.values.any { it.value.isNotBlank() }) Small("Still needed: " + missing.joinToString { it.label.ifEmpty { "more details" } })
        MainButton("Save account", enabled = connected() && now != null && missing.isEmpty() && now.errors.isEmpty(), busy = busy) {
            session.operations.start(key, "Saving") { (session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "")).createPaymentAccount(now!!.named(name).toProto()) }
        }
    }) {
        OpNotice(op) { session.operations.clear(key) }
        problem?.let { Notice(it, Mood.Bad) }
        if (now == null) { if (problem == null) Empty("Loading", if (client == null) "Haveno is still connecting." else "One moment."); return@ScrollPage }
        Body(if (methodId == CRYPTO) "Double-check the address. Trades are paid to exactly this one." else "Use an account in your own name and enter the details exactly as your bank or app shows them.", color = palette.soft)
        // the name is only for the user, so it comes last
        now.fields.sortedBy { it.id == FieldId.ACCOUNT_NAME }.forEach { field ->
            val label = (if (field.id == FieldId.ACCOUNT_NAME) "Name for this account, only for you" else field.label) + if (now.isRequired(field) && field.id != FieldId.ACCOUNT_NAME) "" else " (optional)"
            when (field.component) {
                Component.SELECT_ONE, Component.SELECT_MULTIPLE -> {
                    val options = choices(field); val picked = PaymentForm.selected(now.value(field.id))
                    Group { LinkRow(null, label, when {
                        picked.isEmpty() -> "Choose"
                        picked.size > 4 -> "${picked.size} chosen"
                        else -> picked.joinToString(", ") { code -> options.firstOrNull { it.value == code }?.title ?: code }
                    }) { picking = field } }
                    now.errors[field.id]?.let { Small(it, color = palette.bad) }
                }
                else -> CheckedEntry(now.value(field.id), { form = form?.with(field.id, it) }, label, now.errors[field.id], if (field.component == Component.TEXTAREA) 4 else 1) { check(field) }
            }
        }
    }
    picking?.let { field ->
        if (field.component == Component.SELECT_ONE) Picker(field.label, choices(field), form?.value(field.id), { picking = null }) { form = form?.with(field.id, it) }
        else MultiPicker(field.label, choices(field), PaymentForm.selected(form?.value(field.id).orEmpty()).toSet(), { picking = null }) { form = form?.with(field.id, it.joinToString(",")) }
    }
}

/** Checks the value when the user leaves the field, not while typing. */
@Composable
private fun CheckedEntry(value: String, onChange: (String) -> Unit, label: String, error: String?, lines: Int, onLeave: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Entry(value, onChange, label, Modifier.onFocusChanged { if (focused && !it.isFocused) onLeave(); focused = it.isFocused }, error = error, lines = lines)
}

private fun choices(field: PaymentAccountFormField): List<Option<String>> = when {
    field.supportedCurrenciesCount > 0 -> field.supportedCurrenciesList.map { Option(it.code, it.name.ifBlank { it.code }, it.code) }
    field.supportedCountriesCount > 0 -> field.supportedCountriesList.map { Option(it.code, it.name, it.code) }
    field.supportedSepaEuroCountriesCount + field.supportedSepaNonEuroCountriesCount > 0 -> (field.supportedSepaEuroCountriesList + field.supportedSepaNonEuroCountriesList).map { Option(it.code, it.name, it.code) }
    else -> field.supportedValuesList.map { Option(it, it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MultiPicker(title: String, options: List<Option<String>>, selected: Set<String>, onDismiss: () -> Unit, onChange: (List<String>) -> Unit) {
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = palette.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            val all = selected.size == options.size
            androidx.compose.material3.TextButton({ onChange(if (all) emptyList() else options.map { it.value }) }) { Text(if (all) "Select none" else "Select all") }
            LazyColumn(Modifier.weight(1f, false).heightIn(max = 460.dp)) {
                items(options) { option -> CheckRow(if (option.detail == null || option.detail == option.title) option.title else "${option.title} (${option.detail})", option.value in selected) { on ->
                    onChange(options.map { it.value }.filter { if (it == option.value) on else it in selected })
                } }
            }
            MainButton("Done", Modifier.padding(vertical = 12.dp), onClick = onDismiss)
        }
    }
}

private const val CRYPTO = "BLOCK_CHAINS"
