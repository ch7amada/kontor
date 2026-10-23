package kontor.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import kontor.shared.AccountDto
import kontor.shared.AccountKind
import kontor.shared.CategoryDto
import kontor.shared.DataState
import kontor.shared.Destination
import kontor.shared.ImportRuleDto
import kontor.shared.ImportRuleRequest
import kontor.shared.MailboxConnectionDto
import kontor.shared.MailboxStatusDto
import kontor.shared.MerchantCategoryDto
import kontor.shared.PullResultDto
import kontor.shared.SelectorType
import kontor.shared.StatusDto
import kontor.shared.formatGermanDate
import kontor.shared.parseGermanOrIsoDate
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import kotlinx.serialization.builtins.ListSerializer
import kotlin.time.Clock
import kotlin.time.Instant

private val SelectorType.label: String
    get() = when (this) {
        SelectorType.LABEL -> "Label"
        SelectorType.SENDER -> "Absender"
    }

/** Einstellungen: the Postfach (status, "Jetzt abrufen"), the Importregeln, the Kategorien and the Händler-Kategorien. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun EinstellungenScreen(api: KontorApi) {
    val scope = rememberCoroutineScope()
    val layer = LocalDataLayer.current
    val editsEnabled = LocalEditsEnabled.current
    val accountsResource = rememberResource("api/accounts", ListSerializer(AccountDto.serializer()))
    val rulesResource = rememberResource("api/import-rules", ListSerializer(ImportRuleDto.serializer()))
    val categoriesResource = rememberResource("api/categories", ListSerializer(CategoryDto.serializer()))
    val merchantCategoriesResource = rememberResource("api/merchant-categories", ListSerializer(MerchantCategoryDto.serializer()))
    val statusResource = rememberResource("api/status", StatusDto.serializer())
    val states = listOf(accountsResource.state, rulesResource.state, categoriesResource.state, merchantCategoriesResource.state, statusResource.state)
    val accounts = accountsResource.state.valueOrNull.orEmpty()
    val rules = rulesResource.state.valueOrNull
    val categories = categoriesResource.state.valueOrNull
    val merchantCategories = merchantCategoriesResource.state.valueOrNull
    val server = statusResource.state.valueOrNull
    val status = server?.mailbox
    val connection = server?.mailboxConnection
    // A read that failed with nothing cached to fall back on.
    val loadError = states.any { it is DataState.Unavailable }
    val staleState = states.firstOrNull { it is DataState.Stale }
    var pulling by remember { mutableStateOf(false) }
    var pullMessage by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<ImportRuleDto?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ImportRuleDto?>(null) }
    var categoryDialog by remember { mutableStateOf<CategoryDialogState?>(null) }
    var deletingCategory by remember { mutableStateOf<CategoryDto?>(null) }
    var changingMerchant by remember { mutableStateOf<MerchantCategoryDto?>(null) }
    var savingMerchant by remember { mutableStateOf(false) }
    var merchantError by remember { mutableStateOf<String?>(null) }
    var removingMerchant by remember { mutableStateOf<MerchantCategoryDto?>(null) }

    suspend fun reload() {
        accountsResource.refresh()
        rulesResource.refresh()
        categoriesResource.refresh()
        merchantCategoriesResource.refresh()
        statusResource.refresh()
    }

    fun pullNow() {
        pulling = true
        pullMessage = null
        scope.launch {
            var result: PullResultDto? = null
            val failed = writeError("Abruf nicht möglich. Ist ein Postfach konfiguriert und der Server erreichbar?") { result = layer.call { api.pull() } }
            pullMessage = failed ?: result?.let(::describe)
            layer.refreshAll()
            pulling = false
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { LargeFlexibleTopAppBar(title = { Text(Destination.EINSTELLUNGEN.label) }, scrollBehavior = scrollBehavior) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            staleState?.let { item { OfflineMarker(it) } }
            item { SectionTitle("Postfach") }
            item {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (loadError) Text("Server nicht erreichbar.", color = MaterialTheme.colorScheme.error)
                        status?.let { StatusLines(it, connection) }
                        pullMessage?.let { Text(it) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = ::pullNow, enabled = !pulling && editsEnabled && status?.configured == true) {
                                Text(if (pulling) "Abruf läuft …" else "Jetzt abrufen")
                            }
                            if (loadError) OutlinedButton(onClick = { scope.launch { reload() } }) { Text("Erneut versuchen") }
                        }
                    }
                }
            }
            item { SectionTitle("Importregeln") }
            if (rules?.isEmpty() == true) {
                item { Text("Noch keine Importregeln.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(rules.orEmpty(), key = { it.id }) { rule ->
                ListItem(
                    headlineContent = { Text("${rule.selectorType.label}: ${rule.selector}") },
                    supportingContent = {
                        Text("Konto ${accounts.firstOrNull { it.id == rule.accountId }?.name ?: "?"} · ab ${formatGermanDate(rule.startDate)}")
                    },
                    trailingContent = {
                        Row {
                            TextButton(onClick = { editing = rule }, enabled = editsEnabled) { Text("Bearbeiten") }
                            TextButton(onClick = { deleting = rule }, enabled = editsEnabled) { Text("Löschen") }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
            item {
                Button(onClick = { adding = true }, enabled = editsEnabled && accounts.isNotEmpty()) { Text("Importregel hinzufügen") }
            }
            item { SectionTitle("Kategorien") }
            if (categories?.isEmpty() == true) {
                item { Text("Noch keine Kategorien.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(categories.orEmpty(), key = { "category-${it.id}" }) { category ->
                ListItem(
                    headlineContent = { Text(category.name) },
                    trailingContent = {
                        Row {
                            TextButton(onClick = { categoryDialog = CategoryDialogState.Rename(category) }, enabled = editsEnabled) { Text("Umbenennen") }
                            TextButton(onClick = { deletingCategory = category }, enabled = editsEnabled) { Text("Löschen") }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
            item {
                Button(onClick = { categoryDialog = CategoryDialogState.Add }, enabled = editsEnabled) { Text("Kategorie hinzufügen") }
            }
            item { SectionTitle("Händler-Kategorien") }
            item {
                Text(
                    "Gibst du einem Umsatz eine Kategorie, bekommen neue Umsätze desselben Händlers sie automatisch.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (merchantCategories?.isEmpty() == true) {
                item { Text("Noch keine Händler-Kategorien.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(merchantCategories.orEmpty(), key = { "merchant-${it.merchant}" }) { entry ->
                ListItem(
                    headlineContent = { Text(entry.merchant) },
                    supportingContent = { Text(categories.orEmpty().firstOrNull { it.id == entry.categoryId }?.name ?: "?") },
                    trailingContent = {
                        Row {
                            TextButton(onClick = { changingMerchant = entry }, enabled = editsEnabled) { Text("Ändern") }
                            TextButton(onClick = { removingMerchant = entry }, enabled = editsEnabled) { Text("Löschen") }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
    }

    if (adding || editing != null) {
        ImportRuleDialog(
            accounts = accounts,
            initial = editing,
            onDismiss = { adding = false; editing = null },
            onSave = { request ->
                layer.call { editing?.let { api.updateImportRule(it.id, request) } ?: api.createImportRule(request) }
                layer.refreshAll()
                adding = false
                editing = null
            },
        )
    }
    categoryDialog?.let { state ->
        CategoryNameDialog(
            initial = (state as? CategoryDialogState.Rename)?.category?.name ?: "",
            title = if (state is CategoryDialogState.Rename) "Kategorie umbenennen" else "Neue Kategorie",
            existing = categories.orEmpty().filter { it.id != (state as? CategoryDialogState.Rename)?.category?.id }.map { it.name },
            onDismiss = { categoryDialog = null },
            onSave = { name ->
                when (state) {
                    is CategoryDialogState.Rename -> layer.call { api.renameCategory(state.category.id, name) }
                    CategoryDialogState.Add -> layer.call { api.createCategory(name) }
                }
                layer.refreshAll()
                categoryDialog = null
            },
        )
    }
    deletingCategory?.let { category ->
        AlertDialog(
            onDismissRequest = { deletingCategory = null },
            title = { Text("Kategorie „${category.name}“ löschen?") },
            text = { Text("Zugeordnete Umsätze bleiben erhalten und sind danach ohne Kategorie.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        // The reload below shows whether it still exists.
                        writeError(SAVE_FAILED) { layer.call { api.deleteCategory(category.id) } }
                        layer.refreshAll()
                        deletingCategory = null
                    }
                }, enabled = editsEnabled) { Text("Löschen") }
            },
            dismissButton = { TextButton(onClick = { deletingCategory = null }) { Text("Abbrechen") } },
        )
    }
    changingMerchant?.let { entry ->
        AlertDialog(
            onDismissRequest = { changingMerchant = null; merchantError = null },
            title = { Text("Kategorie für ${entry.merchant}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Gilt für neue Umsätze dieses Händlers. Bisherige Umsätze behalten ihre Kategorie.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        categories.orEmpty().forEach { category ->
                            FilterChip(
                                selected = category.id == entry.categoryId,
                                onClick = {
                                    savingMerchant = true
                                    scope.launch {
                                        merchantError = writeError(SAVE_FAILED) { layer.call { api.changeMerchantCategory(entry.merchant, category.id) } }
                                        layer.refreshAll()
                                        savingMerchant = false
                                        if (merchantError == null) changingMerchant = null
                                    }
                                },
                                enabled = editsEnabled && !savingMerchant,
                                label = { Text(category.name) },
                            )
                        }
                    }
                    merchantError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { changingMerchant = null; merchantError = null }) { Text("Abbrechen") } },
        )
    }
    removingMerchant?.let { entry ->
        AlertDialog(
            onDismissRequest = { removingMerchant = null },
            title = { Text("Händler-Kategorie für „${entry.merchant}“ löschen?") },
            text = { Text("Neue Umsätze dieses Händlers bekommen sie dann nicht mehr automatisch. Bisherige Umsätze behalten ihre Kategorie.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        // The reload below shows whether it still exists.
                        writeError(SAVE_FAILED) { layer.call { api.removeMerchantCategory(entry.merchant) } }
                        layer.refreshAll()
                        removingMerchant = null
                    }
                }, enabled = editsEnabled) { Text("Löschen") }
            },
            dismissButton = { TextButton(onClick = { removingMerchant = null }) { Text("Abbrechen") } },
        )
    }
    deleting?.let { rule ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Importregel löschen?") },
            text = { Text("Bereits importierte Umsätze bleiben erhalten.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        // The reload below shows whether it still exists.
                        writeError(SAVE_FAILED) { layer.call { api.deleteImportRule(rule.id) } }
                        layer.refreshAll()
                        deleting = null
                    }
                }, enabled = editsEnabled) { Text("Löschen") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Abbrechen") } },
        )
    }
}

private sealed interface CategoryDialogState {
    data object Add : CategoryDialogState
    data class Rename(val category: CategoryDto) : CategoryDialogState
}

@Composable
private fun CategoryNameDialog(
    initial: String,
    title: String,
    existing: List<String>,
    onDismiss: () -> Unit,
    onSave: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val trimmed = name.trim()
        error = when {
            trimmed.isEmpty() -> "Name fehlt."
            existing.any { it.equals(trimmed, ignoreCase = true) } -> "Diese Kategorie gibt es schon."
            else -> null
        }
        if (error != null) return
        scope.launch {
            error = writeError(SAVE_FAILED) { onSave(trimmed) }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = LocalEditsEnabled.current) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun StatusLines(status: MailboxStatusDto, connection: MailboxConnectionDto?) {
    if (!status.configured) {
        Text("Kein Postfach konfiguriert. Zugangsdaten gehören in die Server-Konfiguration.")
        return
    }
    connection?.let {
        if (it.ok) Text("Verbindung: in Ordnung")
        else Text("Verbindung: Fehler. ${it.error.orEmpty()}", color = MaterialTheme.colorScheme.error)
    }
    Text(status.lastPullAt?.let { "Letzter Abruf: ${formatMoment(it)}" } ?: "Noch kein Abruf.")
    status.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (status.lastSkippedDkim > 0) {
        val passedFor = status.lastSkippedDomains.ifEmpty { listOf("keine Domain") }.joinToString(", ")
        Text(
            "Beim letzten Abruf ohne DKIM-Bestätigung der Bank übersprungen: ${status.lastSkippedDkim} (DKIM bestanden für: $passedFor)",
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (status.reviewCount > 0) Text("Zum Prüfen: ${status.reviewCount}")
}

private fun formatMoment(instant: Instant): String {
    val local = instant.toLocalDateTime(TimeZone.currentSystemDefault())
    return "${formatGermanDate(local.date)} ${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}"
}

private fun describe(result: PullResultDto): String {
    val parts = mutableListOf("${result.newEmails} neue E-Mails", "${result.transactions} Umsätze")
    if (result.unreadable > 0) parts += "${result.unreadable} nicht lesbar (zum Prüfen)"
    if (result.skippedDkim > 0) parts += "${result.skippedDkim} ohne DKIM-Bestätigung übersprungen"
    return "Abruf beendet: " + parts.joinToString(", ") + "."
}

@Composable
private fun ImportRuleDialog(
    accounts: List<AccountDto>,
    initial: ImportRuleDto?,
    onDismiss: () -> Unit,
    onSave: suspend (ImportRuleRequest) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var type by remember { mutableStateOf(initial?.selectorType ?: SelectorType.LABEL) }
    var selector by remember { mutableStateOf(initial?.selector ?: "") }
    var accountId by remember { mutableStateOf(initial?.accountId ?: accounts.firstOrNull { it.kind == AccountKind.GIRO }?.id ?: accounts.first().id) }
    var startDate by remember {
        mutableStateOf(formatGermanDate(initial?.startDate ?: Clock.System.todayIn(TimeZone.currentSystemDefault())))
    }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val date = parseGermanOrIsoDate(startDate)
        error = when {
            selector.isBlank() -> if (type == SelectorType.LABEL) "Label fehlt." else "Absender fehlt."
            date == null -> "Datum bitte als TT.MM.JJJJ eingeben."
            else -> null
        }
        if (error != null) return
        scope.launch {
            error = writeError(SAVE_FAILED) { onSave(ImportRuleRequest(type, selector.trim(), accountId, date!!)) }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Neue Importregel" else "Importregel bearbeiten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectorType.entries.forEach { option ->
                        FilterChip(selected = type == option, onClick = { type = option }, label = { Text(option.label) })
                    }
                }
                OutlinedTextField(
                    selector,
                    { selector = it },
                    label = { Text(if (type == SelectorType.LABEL) "Name des Labels" else "Absender-Adresse") },
                    singleLine = true,
                )
                Text("Konto")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    accounts.forEach { account ->
                        FilterChip(selected = accountId == account.id, onClick = { accountId = account.id }, label = { Text(account.name) })
                    }
                }
                OutlinedTextField(
                    startDate,
                    { startDate = it },
                    label = { Text("Abrufen ab") },
                    supportingText = { Text("TT.MM.JJJJ") },
                    singleLine = true,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = LocalEditsEnabled.current) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
