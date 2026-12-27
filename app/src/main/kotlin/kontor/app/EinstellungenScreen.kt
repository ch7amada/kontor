package kontor.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import kontor.android.StoredMailboxConfig
import kontor.core.Account
import kontor.core.AccountKind
import kontor.core.Category
import kontor.core.DATE_HINT
import kontor.core.DEFAULT_BANK_DOMAIN
import kontor.core.Destination
import kontor.core.ImportRule
import kontor.core.ImportRuleRequest
import kontor.core.MailboxConnection
import kontor.core.MailboxStatus
import kontor.core.MerchantCategory
import kontor.core.PullResult
import kontor.core.SelectorType
import kontor.core.formatGermanDate
import kontor.core.normalizeBankDomain
import kontor.core.parseGermanOrIsoDate
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import kotlin.time.Clock
import kotlin.time.Instant

private val SelectorType.label: String
    get() = when (this) {
        SelectorType.LABEL -> "Label"
        SelectorType.SENDER -> "Absender"
    }

/**
 * Einstellungen: Postfach (IMAP configuration, connection check, "Jetzt abrufen"), Importregeln, Kategorien,
 * Händler-Kategorien, and local SQLite database export/import.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EinstellungenScreen() {
    val scope = rememberCoroutineScope()
    val container = LocalKontor.current
    val snackbarHostState = remember { SnackbarHostState() }
    val dataVersion by container.dataVersion.collectAsState()

    val accounts = rememberKontorQuery { service.accounts() }.value.orEmpty()
    val accountNames = remember(accounts) { accounts.associate { it.id to it.name } }
    val rules = rememberKontorQuery { service.importRules() }.value
    val categories = rememberKontorQuery { service.categories() }.value
    val categoryNames = remember(categories) { categories.orEmpty().associate { it.id to it.name } }
    val merchantCategories = rememberKontorQuery { service.merchantCategories() }.value
    val mailboxStatus = rememberKontorQuery { service.status(checkConnection = false).mailbox }.value
    val storedMailbox = rememberKontorQuery { mailboxConfig() }.value

    // Live IMAP connection check runs asynchronously so Einstellungen renders immediately.
    var connection by remember { mutableStateOf<MailboxConnection?>(null) }
    var checkingConnection by remember { mutableStateOf(false) }
    var connectionGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(container, storedMailbox, dataVersion, connectionGeneration) {
        if (storedMailbox == null) {
            connection = null
            checkingConnection = false
        } else {
            checkingConnection = true
            connection = container.service.status(checkConnection = true, forceConnectionCheck = connectionGeneration > 0).mailboxConnection
            checkingConnection = false
        }
    }

    var pulling by remember { mutableStateOf(false) }
    var pullMessage by remember { mutableStateOf<String?>(null) }
    var editingMailbox by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ImportRule?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ImportRule?>(null) }
    var categoryDialog by remember { mutableStateOf<CategoryDialogState?>(null) }
    var deletingCategory by remember { mutableStateOf<Category?>(null) }
    var changingMerchant by remember { mutableStateOf<MerchantCategory?>(null) }
    var savingMerchant by remember { mutableStateOf(false) }
    var merchantError by remember { mutableStateOf<String?>(null) }
    var removingMerchant by remember { mutableStateOf<MerchantCategory?>(null) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var busyBackup by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busyBackup = true
        scope.launch {
            val failed = runKontorAction("Export fehlgeschlagen.") { container.exportDatabaseTo(uri) }
            busyBackup = false
            snackbarHostState.showSnackbar(failed ?: "Datenbank exportiert")
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingImportUri = uri
    }

    fun pullNow() {
        pulling = true
        pullMessage = null
        scope.launch {
            var result: PullResult? = null
            val failed = runKontorAction("Abruf fehlgeschlagen.") { result = container.pull() }
            pullMessage = failed ?: result?.let(::describe)
            pulling = false
        }
    }

    KontorScreen(title = Destination.EINSTELLUNGEN.label, snackbarHostState = snackbarHostState) {
        item(key = "mailbox", contentType = "mailbox") {
            PostfachCard(
                config = storedMailbox,
                status = mailboxStatus,
                connection = connection,
                checkingConnection = checkingConnection,
                pulling = pulling,
                pullMessage = pullMessage,
                onPull = ::pullNow,
                onConfigure = { editingMailbox = true },
            )
        }

        item(key = "rules-header", contentType = "header") { SectionHeader("Importregeln", rules?.size) }
        if (rules?.isEmpty() == true) item(key = "rules-empty", contentType = "hint") { EmptyHint("Noch keine Importregeln. Sie legen fest, welche E-Mails Kontor liest.") }
        item(key = "rules", contentType = "rules") {
            SegmentedGroup(
                rules.orEmpty(),
                footer = { shapes -> AddRow("Importregel hinzufügen", shapes, enabled = accounts.isNotEmpty()) { adding = true } },
            ) { rule, shapes ->
                SegmentedListItem(
                    onClick = { editing = rule },
                    shapes = shapes,
                    colors = groupRowColors(),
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
                    trailingContent = { DeleteButton("Importregel löschen") { deleting = rule } },
                ) {
                    Text(rule.selector, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        item(key = "categories-header", contentType = "header") { SectionHeader("Kategorien", categories?.size) }
        if (categories?.isEmpty() == true) item(key = "categories-empty", contentType = "hint") { EmptyHint("Noch keine Kategorien.") }
        item(key = "categories", contentType = "categories") {
            SegmentedGroup(
                categories.orEmpty(),
                footer = { shapes -> AddRow("Kategorie hinzufügen", shapes) { categoryDialog = CategoryDialogState.Add } },
            ) { category, shapes ->
                SegmentedListItem(
                    onClick = { categoryDialog = CategoryDialogState.Rename(category) },
                    shapes = shapes,
                    colors = groupRowColors(),
                    leadingContent = { NameAvatar(category.name, AvatarKind.CATEGORY) },
                    trailingContent = { DeleteButton("Kategorie löschen") { deletingCategory = category } },
                ) {
                    Text(category.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        item(key = "merchants-header", contentType = "header") { SectionHeader("Händler-Kategorien", merchantCategories?.size) }
        item(key = "merchants-hint", contentType = "hint") {
            EmptyHint("Gibst du einem Umsatz eine Kategorie, bekommen bestehende Umsätze desselben Händlers ohne Kategorie und neue Umsätze sie automatisch. Mit „Ausnahme“ gilt sie nur für diesen einen Umsatz.")
        }
        if (merchantCategories?.isEmpty() == true) item(key = "merchants-empty", contentType = "hint") { EmptyHint("Noch keine Händler-Kategorien.") }
        item(key = "merchants", contentType = "merchants") {
            SegmentedGroup(merchantCategories.orEmpty()) { entry, shapes ->
                SegmentedListItem(
                    onClick = { changingMerchant = entry },
                    shapes = shapes,
                    colors = groupRowColors(),
                    leadingContent = { NameAvatar(entry.merchant, AvatarKind.MERCHANT) },
                    supportingContent = { CategoryTag(categoryNames[entry.categoryId] ?: "?") },
                    trailingContent = { DeleteButton("Händler-Kategorie löschen") { removingMerchant = entry } },
                ) {
                    Text(entry.merchant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        item(key = "database-header", contentType = "header") { SectionHeader("Datenbank") }
        item(key = "database", contentType = "database") {
            val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
            val actions = listOf(
                DatabaseAction(
                    title = "Datenbank exportieren",
                    subtitle = "Sicherung als SQLite-Datei speichern",
                    icon = KontorIcons.Upload,
                    onClick = { exportLauncher.launch("kontor-backup-$today.db") },
                ),
                DatabaseAction(
                    title = "Datenbank importieren",
                    subtitle = "Kontor-Datenbank aus Datei wiederherstellen",
                    icon = KontorIcons.Download,
                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                ),
            )
            SegmentedGroup(actions) { action, shapes ->
                SegmentedListItem(
                    onClick = action.onClick,
                    shapes = shapes,
                    colors = groupRowColors(),
                    enabled = !busyBackup,
                    verticalAlignment = Alignment.CenterVertically,
                    leadingContent = {
                        ShapeIcon(
                            MaterialShapes.Cookie6Sided.toShape(),
                            MaterialTheme.colorScheme.secondaryContainer,
                            MaterialTheme.colorScheme.onSecondaryContainer,
                            icon = action.icon,
                        )
                    },
                    supportingContent = { Text(action.subtitle) },
                    trailingContent = { Icon(KontorIcons.ChevronRight, contentDescription = null) },
                ) {
                    Text(action.title)
                }
            }
        }
    }

    if (editingMailbox) {
        MailboxSettingsDialog(
            initial = storedMailbox,
            onDismiss = { editingMailbox = false },
            onSave = { config ->
                container.saveMailboxConfig(config)
                connectionGeneration++
                editingMailbox = false
                scope.launch { snackbarHostState.showSnackbar("Postfach gespeichert") }
            },
            onClear = {
                container.clearMailboxConfig()
                connectionGeneration++
                editingMailbox = false
                scope.launch { snackbarHostState.showSnackbar("Postfach entfernt") }
            },
        )
    }

    if (adding || editing != null) {
        ImportRuleDialog(
            accounts = accounts,
            initial = editing,
            onDismiss = { adding = false; editing = null },
            onSave = { request ->
                editing?.let { container.service.updateImportRule(it.id, request) } ?: container.service.createImportRule(request)
                container.notifyChanged()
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
                    is CategoryDialogState.Rename -> container.service.renameCategory(state.category.id, name)
                    CategoryDialogState.Add -> container.service.createCategory(name)
                }
                container.notifyChanged()
                categoryDialog = null
            },
        )
    }
    deletingCategory?.let { category ->
        ConfirmDeleteDialog(
            title = "Kategorie „${category.name}“ löschen?",
            text = "Zugeordnete Umsätze bleiben erhalten und sind danach ohne Kategorie.",
            onDismiss = { deletingCategory = null },
            onDelete = {
                container.service.deleteCategory(category.id)
                container.notifyChanged()
            },
        )
    }
    changingMerchant?.let { entry ->
        KontorDialog(
            onDismissRequest = { changingMerchant = null; merchantError = null },
            icon = { NameAvatar(entry.merchant, AvatarKind.MERCHANT, size = 56.dp) },
            title = { DialogTitle("Kategorie für ${entry.merchant}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Gilt für neue Umsätze und Umsätze dieses Händlers ohne Kategorie. Bereits kategorisierte Umsätze behalten ihre Kategorie.")
                    CategoryChips(
                        categories.orEmpty(),
                        entry.categoryId,
                        { id ->
                            if (id != null) {
                                savingMerchant = true
                                scope.launch {
                                    merchantError = runKontorAction {
                                        container.service.changeMerchantCategory(entry.merchant, id)
                                        container.notifyChanged()
                                    }
                                    savingMerchant = false
                                    if (merchantError == null) changingMerchant = null
                                }
                            }
                        },
                        enabled = !savingMerchant,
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
            onDelete = {
                container.service.removeMerchantCategory(entry.merchant)
                container.notifyChanged()
            },
        )
    }
    deleting?.let { rule ->
        ConfirmDeleteDialog(
            title = "Importregel löschen?",
            text = "Bereits importierte Umsätze bleiben erhalten.",
            onDismiss = { deleting = null },
            onDelete = {
                container.service.deleteImportRule(rule.id)
                container.notifyChanged()
            },
        )
    }
    pendingImportUri?.let { uri ->
        KontorDialog(
            onDismissRequest = { if (!busyBackup) pendingImportUri = null },
            icon = { Icon(KontorIcons.Download, contentDescription = null) },
            iconContentColor = MaterialTheme.colorScheme.error,
            title = { DialogTitle("Datenbank importieren?") },
            text = {
                Text("Alle aktuellen Umsätze, Regeln und Kategorien auf diesem Gerät werden durch die ausgewählte Datenbank ersetzt.")
            },
            confirmButton = {
                ConfirmButton("Importieren", destructive = true, enabled = !busyBackup, onClick = {
                    busyBackup = true
                    scope.launch {
                        val failed = runKontorAction("Import fehlgeschlagen.") { container.importDatabaseFrom(uri) }
                        busyBackup = false
                        pendingImportUri = null
                        snackbarHostState.showSnackbar(failed ?: "Datenbank importiert")
                    }
                })
            },
            dismissButton = { CancelButton { if (!busyBackup) pendingImportUri = null } },
        )
    }
}

private class DatabaseAction(
    val title: String,
    val subtitle: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val onClick: () -> Unit,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun PostfachCard(
    config: StoredMailboxConfig?,
    status: MailboxStatus?,
    connection: MailboxConnection?,
    checkingConnection: Boolean,
    pulling: Boolean,
    pullMessage: String?,
    onPull: () -> Unit,
    onConfigure: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val configured = status?.configured == true && config != null
    val broken = configured && connection?.ok == false
    val headline = when {
        status == null -> "Wird geladen …"
        !configured -> "Nicht eingerichtet"
        checkingConnection && connection == null -> "Verbindung wird geprüft …"
        connection?.ok == false -> "Verbindungsfehler"
        else -> config.user
    }
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.groupColor),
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
                Column(Modifier.weight(1f)) {
                    Text("Postfach", style = MaterialTheme.typography.titleLargeEmphasized)
                    Text(
                        headline,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (broken) colors.error else colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            status?.let { StatusLines(it, connection) }
            pullMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (configured) {
                    Button(onClick = onPull, enabled = !pulling, shapes = ButtonDefaults.shapes()) {
                        if (pulling) {
                            LoadingIndicator(Modifier.size(ButtonDefaults.IconSize), color = LocalContentColor.current)
                        } else {
                            Icon(KontorIcons.Refresh, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        }
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(if (pulling) "Abruf läuft …" else "Jetzt abrufen")
                    }
                    OutlinedButton(onClick = onConfigure, shapes = ButtonDefaults.shapes()) {
                        Icon(KontorIcons.Edit, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Bearbeiten")
                    }
                } else {
                    Button(onClick = onConfigure, shapes = ButtonDefaults.shapes()) {
                        Icon(KontorIcons.Mail, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Postfach einrichten")
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusLines(status: MailboxStatus, connection: MailboxConnection?) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!status.configured) {
            Text(
                "Richte dein Gmail- oder IMAP-Postfach mit einem App-Passwort ein, damit Kontor Bank-E-Mails automatisch abrufen kann.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MailboxSettingsDialog(
    initial: StoredMailboxConfig?,
    onDismiss: () -> Unit,
    onSave: suspend (StoredMailboxConfig) -> Unit,
    onClear: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var user by remember { mutableStateOf(initial?.user ?: "") }
    var password by remember { mutableStateOf(initial?.password ?: "") }
    var host by remember { mutableStateOf(initial?.host ?: "imap.gmail.com") }
    var portText by remember { mutableStateOf((initial?.port ?: 993).toString()) }
    var bankDomain by remember { mutableStateOf(initial?.bankDomain ?: DEFAULT_BANK_DOMAIN) }
    var showAdvanced by remember {
        mutableStateOf(
            initial != null && (initial.host != "imap.gmail.com" || initial.port != 993 || initial.bankDomain != DEFAULT_BANK_DOMAIN),
        )
    }
    var userError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var portError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    fun submit() {
        val port = portText.trim().toIntOrNull()
        userError = if (user.isBlank()) "E-Mail-Adresse fehlt." else null
        passwordError = if (password.filterNot { it.isWhitespace() }.isEmpty()) "App-Passwort fehlt." else null
        portError = if (port == null || port !in 1..65535) "Port muss zwischen 1 und 65535 liegen." else null
        if (userError != null || passwordError != null || portError != null) return
        val config = StoredMailboxConfig(
            user = user.trim(),
            password = password.filterNot { it.isWhitespace() },
            host = host.trim().ifEmpty { "imap.gmail.com" },
            port = port!!,
            ssl = true,
            bankDomain = normalizeBankDomain(bankDomain),
        )
        scope.launch {
            error = runKontorAction { onSave(config) }
        }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.Mail, contentDescription = null) },
        title = { DialogTitle(if (initial == null) "Postfach einrichten" else "Postfach bearbeiten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FormField(
                    value = user,
                    onValueChange = { user = it; userError = null },
                    label = "E-Mail-Adresse",
                    error = userError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                )
                PasswordField(
                    value = password,
                    onValueChange = { password = it; passwordError = null },
                    label = "App-Passwort",
                    error = passwordError,
                    hint = "Gmail App-Passwort (Leerzeichen werden ignoriert)",
                    imeAction = if (showAdvanced) ImeAction.Next else ImeAction.Done,
                )
                TextButton(onClick = { showAdvanced = !showAdvanced }) {
                    Text(if (showAdvanced) "Erweiterte Einstellungen ausblenden" else "Erweiterte Einstellungen")
                }
                if (showAdvanced) {
                    FormField(
                        value = host,
                        onValueChange = { host = it },
                        label = "IMAP-Server",
                        hint = "Standard: imap.gmail.com",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                    )
                    FormField(
                        value = portText,
                        onValueChange = { portText = it; portError = null },
                        label = "Port (SSL/TLS)",
                        error = portError,
                        hint = "Standard: 993",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                    )
                    FormField(
                        value = bankDomain,
                        onValueChange = { bankDomain = it },
                        label = "Bank-Domain (DKIM)",
                        hint = "Standard: $DEFAULT_BANK_DOMAIN",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    )
                }
                DialogStatus(error)
                if (initial != null) {
                    OutlinedButton(
                        onClick = { confirmClear = true },
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Icon(KontorIcons.Delete, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Postfach entfernen")
                    }
                }
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit) },
        dismissButton = { CancelButton(onDismiss) },
    )

    if (confirmClear) {
        KontorDialog(
            onDismissRequest = { confirmClear = false },
            icon = { Icon(KontorIcons.Delete, contentDescription = null) },
            iconContentColor = MaterialTheme.colorScheme.error,
            title = { DialogTitle("Postfach entfernen?") },
            text = { Text("Die gespeicherten Zugangsdaten werden gelöscht. Bereits importierte Umsätze bleiben erhalten.") },
            confirmButton = {
                ConfirmButton("Entfernen", destructive = true, onClick = {
                    confirmClear = false
                    scope.launch { onClear() }
                })
            },
            dismissButton = { CancelButton { confirmClear = false } },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AddRow(text: String, shapes: ListItemShapes, enabled: Boolean = true, onClick: () -> Unit) {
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
private fun DeleteButton(description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(KontorIcons.DeleteOutline, contentDescription = description, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(text, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ConfirmDeleteDialog(title: String, text: String, onDismiss: () -> Unit, onDelete: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.Delete, contentDescription = null) },
        iconContentColor = MaterialTheme.colorScheme.error,
        title = { DialogTitle(title) },
        text = { Text(text) },
        confirmButton = {
            ConfirmButton("Löschen", destructive = true, onClick = {
                scope.launch {
                    runKontorAction { onDelete() }
                    onDismiss()
                }
            })
        },
        dismissButton = { CancelButton(onDismiss) },
    )
}

private sealed interface CategoryDialogState {
    data object Add : CategoryDialogState
    data class Rename(val category: Category) : CategoryDialogState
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
            error = runKontorAction { onSave(trimmed) }
        }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.Label, contentDescription = null) },
        title = { DialogTitle(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FormField(
                    name, { name = it; nameError = null }, "Name", error = nameError,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                )
                DialogStatus(error)
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit) },
        dismissButton = { CancelButton(onDismiss) },
    )
}

private fun formatMoment(instant: Instant): String {
    val local = instant.toLocalDateTime(TimeZone.currentSystemDefault())
    return "${formatGermanDate(local.date)} ${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}"
}

private fun describe(result: PullResult): String {
    val parts = mutableListOf("${result.newEmails} neue E-Mails", "${result.transactions} Umsätze")
    if (result.unreadable > 0) parts += "${result.unreadable} nicht lesbar (zum Prüfen)"
    if (result.skippedDkim > 0) parts += "${result.skippedDkim} ohne DKIM-Bestätigung übersprungen"
    return "Abruf beendet: " + parts.joinToString(", ") + "."
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ImportRuleDialog(
    accounts: List<Account>,
    initial: ImportRule?,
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
    var selectorError by remember { mutableStateOf<String?>(null) }
    var dateError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val dateFocus = remember { FocusRequester() }

    fun submit() {
        val date = parseGermanOrIsoDate(startDate)
        selectorError = if (selector.isBlank()) (if (type == SelectorType.LABEL) "Label fehlt." else "Absender fehlt.") else null
        dateError = if (date == null) "Datum bitte als $DATE_HINT eingeben." else null
        if (selectorError != null || dateError != null) return
        scope.launch {
            error = runKontorAction { onSave(ImportRuleRequest(type, selector.trim(), accountId, date!!)) }
        }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.Mail, contentDescription = null) },
        title = { DialogTitle(if (initial == null) "Neue Importregel" else "Importregel bearbeiten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit) },
        dismissButton = { CancelButton(onDismiss) },
    )
}
