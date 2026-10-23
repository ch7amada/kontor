package kontor.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kontor.shared.AccountDto
import kontor.shared.AccountKind
import kontor.shared.CategoryDto
import kontor.shared.DATE_HINT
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

/**
 * Einstellungen: the Postfach (status, "Jetzt abrufen"), the Importregeln, the Kategorien, the Händler-Kategorien and,
 * where it can change ([onChangeServer] is not null, i.e. Android), the server address.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EinstellungenScreen(api: KontorApi, serverUrl: String, onChangeServer: (() -> Unit)?) {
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
    val accountNames = remember(accounts) { accounts.associate { it.id to it.name } }
    val rules = rulesResource.state.valueOrNull
    val categories = categoriesResource.state.valueOrNull
    val categoryNames = remember(categories) { categories.orEmpty().associate { it.id to it.name } }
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

    KontorScreen(title = Destination.EINSTELLUNGEN.label) {
        staleState?.let { item(key = "offline") { OfflineMarker(it) } }
        item(key = "mailbox") {
            PostfachCard(
                status = status,
                connection = connection,
                loadError = loadError,
                pulling = pulling,
                pullMessage = pullMessage,
                canPull = !pulling && editsEnabled && status?.configured == true,
                onPull = ::pullNow,
                onRetry = { layer.refreshAll() },
            )
        }

        item(key = "rules-header") { SectionHeader("Importregeln", rules?.size) }
        if (rules?.isEmpty() == true) item(key = "rules-empty") { EmptyHint("Noch keine Importregeln. Sie legen fest, welche E-Mails Kontor liest.") }
        item(key = "rules") {
            SegmentedGroup(
                rules.orEmpty(),
                footer = { shapes -> AddRow("Importregel hinzufügen", shapes, enabled = editsEnabled && accounts.isNotEmpty()) { adding = true } },
            ) { rule, shapes ->
                SegmentedListItem(
                    onClick = { editing = rule },
                    shapes = shapes,
                    colors = groupRowColors(),
                    enabled = editsEnabled,
                    leadingContent = {
                        ShapeIcon(
                            MaterialShapes.Cookie6Sided.toShape(),
                            MaterialTheme.colorScheme.secondaryContainer,
                            MaterialTheme.colorScheme.onSecondaryContainer,
                            icon = if (rule.selectorType == SelectorType.LABEL) KontorIcons.Label else KontorIcons.Mail,
                        )
                    },
                    overlineContent = { Text(rule.selectorType.label) },
                    supportingContent = { Text("Konto ${accountNames[rule.accountId] ?: "?"} · ab ${formatGermanDate(rule.startDate)}") },
                    trailingContent = { DeleteButton("Importregel löschen", editsEnabled) { deleting = rule } },
                ) {
                    Text(rule.selector, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        item(key = "categories-header") { SectionHeader("Kategorien", categories?.size) }
        if (categories?.isEmpty() == true) item(key = "categories-empty") { EmptyHint("Noch keine Kategorien.") }
        item(key = "categories") {
            SegmentedGroup(
                categories.orEmpty(),
                footer = { shapes -> AddRow("Kategorie hinzufügen", shapes, enabled = editsEnabled) { categoryDialog = CategoryDialogState.Add } },
            ) { category, shapes ->
                SegmentedListItem(
                    onClick = { categoryDialog = CategoryDialogState.Rename(category) },
                    shapes = shapes,
                    colors = groupRowColors(),
                    enabled = editsEnabled,
                    leadingContent = { NameAvatar(category.name) },
                    trailingContent = { DeleteButton("Kategorie löschen", editsEnabled) { deletingCategory = category } },
                ) {
                    Text(category.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        item(key = "merchants-header") { SectionHeader("Händler-Kategorien", merchantCategories?.size) }
        item(key = "merchants-hint") {
            EmptyHint("Gibst du einem Umsatz eine Kategorie, bekommen neue Umsätze desselben Händlers sie automatisch.")
        }
        if (merchantCategories?.isEmpty() == true) item(key = "merchants-empty") { EmptyHint("Noch keine Händler-Kategorien.") }
        item(key = "merchants") {
            SegmentedGroup(merchantCategories.orEmpty()) { entry, shapes ->
                SegmentedListItem(
                    onClick = { changingMerchant = entry },
                    shapes = shapes,
                    colors = groupRowColors(),
                    enabled = editsEnabled,
                    leadingContent = { NameAvatar(entry.merchant) },
                    supportingContent = { CategoryTag(categoryNames[entry.categoryId] ?: "?", suggested = false) },
                    trailingContent = { DeleteButton("Händler-Kategorie löschen", editsEnabled) { removingMerchant = entry } },
                ) {
                    Text(entry.merchant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (onChangeServer != null) {
            item(key = "server-header") { SectionHeader("Server") }
            item(key = "server") {
                // Not gated on LocalEditsEnabled: a wrong or moved address is exactly when it is needed.
                SegmentedGroup(listOf(serverUrl)) { url, shapes ->
                    SegmentedListItem(
                        onClick = onChangeServer,
                        shapes = shapes,
                        colors = groupRowColors(),
                        verticalAlignment = Alignment.CenterVertically,
                        leadingContent = {
                            ShapeIcon(
                                MaterialShapes.Cookie6Sided.toShape(),
                                MaterialTheme.colorScheme.secondaryContainer,
                                MaterialTheme.colorScheme.onSecondaryContainer,
                                icon = KontorIcons.Dns,
                            )
                        },
                        supportingContent = { Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingContent = { Icon(KontorIcons.ChevronRight, contentDescription = null) },
                    ) {
                        Text("Server-Adresse ändern")
                    }
                }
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
        ConfirmDeleteDialog(
            title = "Kategorie „${category.name}“ löschen?",
            text = "Zugeordnete Umsätze bleiben erhalten und sind danach ohne Kategorie.",
            onDismiss = { deletingCategory = null },
            onDelete = { api.deleteCategory(category.id) },
        )
    }
    changingMerchant?.let { entry ->
        KontorDialog(
            onDismissRequest = { changingMerchant = null; merchantError = null },
            icon = { NameAvatar(entry.merchant, size = 56.dp) },
            title = { DialogTitle("Kategorie für ${entry.merchant}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Gilt für neue Umsätze dieses Händlers. Bisherige Umsätze behalten ihre Kategorie.")
                    CategoryChips(
                        categories.orEmpty(),
                        entry.categoryId,
                        { id ->
                            if (id != null) {
                                savingMerchant = true
                                scope.launch {
                                    merchantError = writeError(SAVE_FAILED) { layer.call { api.changeMerchantCategory(entry.merchant, id) } }
                                    layer.refreshAll()
                                    savingMerchant = false
                                    if (merchantError == null) changingMerchant = null
                                }
                            }
                        },
                        enabled = editsEnabled && !savingMerchant,
                    )
                    DialogStatus(merchantError)
                }
            },
            confirmButton = {},
            dismissButton = { CancelButton { changingMerchant = null; merchantError = null } },
        )
    }
    removingMerchant?.let { entry ->
        ConfirmDeleteDialog(
            title = "Händler-Kategorie für „${entry.merchant}“ löschen?",
            text = "Neue Umsätze dieses Händlers bekommen sie dann nicht mehr automatisch. Bisherige Umsätze behalten ihre Kategorie.",
            onDismiss = { removingMerchant = null },
            onDelete = { api.removeMerchantCategory(entry.merchant) },
        )
    }
    deleting?.let { rule ->
        ConfirmDeleteDialog(
            title = "Importregel löschen?",
            text = "Bereits importierte Umsätze bleiben erhalten.",
            onDismiss = { deleting = null },
            onDelete = { api.deleteImportRule(rule.id) },
        )
    }
}

/** The Postfach: whether it is configured and reachable, the last Abruf, and "Jetzt abrufen". */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun PostfachCard(
    status: MailboxStatusDto?,
    connection: MailboxConnectionDto?,
    loadError: Boolean,
    pulling: Boolean,
    pullMessage: String?,
    canPull: Boolean,
    onPull: () -> Unit,
    onRetry: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val broken = loadError || connection?.ok == false
    val headline = when {
        loadError -> "Server nicht erreichbar"
        status == null -> "Wird geladen …"
        !status.configured -> "Nicht eingerichtet"
        connection?.ok == false -> "Verbindungsfehler"
        else -> "Verbunden"
    }
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ShapeIcon(
                    MaterialShapes.Cookie9Sided.toShape(),
                    if (broken) colors.errorContainer else colors.primaryContainer,
                    if (broken) colors.onErrorContainer else colors.onPrimaryContainer,
                    icon = if (broken) KontorIcons.CloudOff else KontorIcons.Mail,
                    size = 56.dp,
                )
                Column {
                    Text("Postfach", style = MaterialTheme.typography.titleLargeEmphasized)
                    Text(headline, style = MaterialTheme.typography.labelLarge, color = if (broken) colors.error else colors.onSurfaceVariant)
                }
            }
            status?.let { StatusLines(it, connection) }
            pullMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onPull, enabled = canPull, shapes = ButtonDefaults.shapes()) {
                    if (pulling) {
                        LoadingIndicator(Modifier.size(ButtonDefaults.IconSize), color = LocalContentColor.current)
                    } else {
                        Icon(KontorIcons.Refresh, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    }
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(if (pulling) "Abruf läuft …" else "Jetzt abrufen")
                }
                if (loadError) OutlinedButton(onClick = onRetry, shapes = ButtonDefaults.shapes()) { Text("Erneut versuchen") }
            }
        }
    }
}

@Composable
private fun StatusLines(status: MailboxStatusDto, connection: MailboxConnectionDto?) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!status.configured) {
            Text("Kein Postfach konfiguriert. Zugangsdaten gehören in die Server-Konfiguration.", style = MaterialTheme.typography.bodyMedium)
            return
        }
        connection?.let { if (!it.ok) ErrorText("Verbindung: Fehler. ${it.error.orEmpty()}") }
        Text(
            status.lastPullAt?.let { "Letzter Abruf: ${formatMoment(it)}" } ?: "Noch kein Abruf.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        status.lastError?.let { ErrorText(it) }
        if (status.lastSkippedDkim > 0) {
            val passedFor = status.lastSkippedDomains.ifEmpty { listOf("keine Domain") }.joinToString(", ")
            ErrorText("Beim letzten Abruf ohne DKIM-Bestätigung der Bank übersprungen: ${status.lastSkippedDkim} (DKIM bestanden für: $passedFor)")
        }
        if (status.reviewCount > 0) Text("Zum Prüfen: ${status.reviewCount}", style = MaterialTheme.typography.bodyMedium)
    }
}

/** The last row of a group: adds an entry. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AddRow(text: String, shapes: ListItemShapes, enabled: Boolean, onClick: () -> Unit) {
    SegmentedListItem(
        onClick = onClick,
        shapes = shapes,
        colors = groupRowColors(),
        enabled = enabled,
        leadingContent = {
            ShapeIcon(MaterialShapes.Circle.toShape(), MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, icon = KontorIcons.Add)
        },
    ) {
        Text(text, color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DeleteButton(description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(KontorIcons.DeleteOutline, contentDescription = description, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(text, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Asks before deleting; on confirm runs [onDelete] and reloads, which also shows whether the entry still exists. */
@Composable
private fun ConfirmDeleteDialog(title: String, text: String, onDismiss: () -> Unit, onDelete: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    val layer = LocalDataLayer.current
    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.Delete, contentDescription = null) },
        iconContentColor = MaterialTheme.colorScheme.error,
        title = { DialogTitle(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text)
                DialogStatus(null)
            }
        },
        confirmButton = {
            ConfirmButton("Löschen", destructive = true, enabled = LocalEditsEnabled.current, onClick = {
                scope.launch {
                    writeError(SAVE_FAILED) { layer.call { onDelete() } }
                    layer.refreshAll()
                    onDismiss()
                }
            })
        },
        dismissButton = { CancelButton(onDismiss) },
    )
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
    // The name's problem is shown on the field; [error] is only what the server said.
    var nameError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val trimmed = name.trim()
        nameError = when {
            trimmed.isEmpty() -> "Name fehlt."
            existing.any { it.equals(trimmed, ignoreCase = true) } -> "Diese Kategorie gibt es schon."
            else -> null
        }
        if (nameError != null) return
        scope.launch {
            error = writeError(SAVE_FAILED) { onSave(trimmed) }
        }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.Label, contentDescription = null) },
        title = { DialogTitle(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FormField(
                    name, { name = it; nameError = null }, "Name", error = nameError,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                )
                DialogStatus(error)
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit, enabled = LocalEditsEnabled.current) },
        dismissButton = { CancelButton(onDismiss) },
    )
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
    // A field's problem is shown on that field; [error] is only what the server said.
    var selectorError by remember { mutableStateOf<String?>(null) }
    var dateError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    // The Konto choice sits between the two fields, so "Next" jumps over it.
    val dateFocus = remember { FocusRequester() }

    fun submit() {
        val date = parseGermanOrIsoDate(startDate)
        selectorError = if (selector.isBlank()) (if (type == SelectorType.LABEL) "Label fehlt." else "Absender fehlt.") else null
        dateError = if (date == null) "Datum bitte als $DATE_HINT eingeben." else null
        if (selectorError != null || dateError != null) return
        scope.launch {
            error = writeError(SAVE_FAILED) { onSave(ImportRuleRequest(type, selector.trim(), accountId, date!!)) }
        }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.Mail, contentDescription = null) },
        title = { DialogTitle(if (initial == null) "Neue Importregel" else "Importregel bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ConnectedChoice(
                    SelectorType.entries.map { Choice(it, it.label, if (it == SelectorType.LABEL) KontorIcons.Label else KontorIcons.Mail) },
                    selected = type,
                    onSelect = { type = it },
                )
                FormField(
                    selector,
                    { selector = it; selectorError = null },
                    if (type == SelectorType.LABEL) "Name des Labels" else "Absender-Adresse",
                    error = selectorError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (type == SelectorType.SENDER) KeyboardType.Email else KeyboardType.Text,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(onNext = { dateFocus.requestFocus() }),
                )
                AccountChoice(accounts, accountId, { accountId = it })
                DateField(
                    startDate, { startDate = it; dateError = null }, Modifier.focusRequester(dateFocus), label = "Abrufen ab", error = dateError,
                    imeAction = ImeAction.Done,
                )
                DialogStatus(error)
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit, enabled = LocalEditsEnabled.current) },
        dismissButton = { CancelButton(onDismiss) },
    )
}
