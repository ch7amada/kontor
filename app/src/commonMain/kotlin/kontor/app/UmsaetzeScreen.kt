package kontor.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kontor.shared.AccountDto
import kontor.shared.AccountKind
import kontor.shared.CategoryDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.DataState
import kontor.shared.Destination
import kontor.shared.Direction
import kontor.shared.Origin
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kontor.shared.formatDayLabel
import kontor.shared.formatEuro
import kontor.shared.formatGermanDate
import kontor.shared.formatMonthLabel
import kontor.shared.monthKey
import kontor.shared.parseGermanOrIsoDate
import kontor.shared.groupByDay
import kontor.shared.parseEuroCents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlinx.serialization.builtins.ListSerializer
import kotlin.math.abs
import kotlin.time.Clock

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
fun UmsaetzeScreen(api: KontorApi, onChangeServer: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    val layer = LocalDataLayer.current
    val editsEnabled = LocalEditsEnabled.current
    val accountsResource = rememberResource("api/accounts", ListSerializer(AccountDto.serializer()))
    var query by remember { mutableStateOf("") }
    var monthFilter by remember { mutableStateOf<String?>(null) }
    var categoryFilter by remember { mutableStateOf<Long?>(null) }
    var accountFilter by remember { mutableStateOf<Long?>(null) }
    // The search waits for a short pause in typing, so not every keystroke asks the server.
    var searchTerm by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        if (query.isNotEmpty()) delay(250)
        searchTerm = query.trim()
    }
    val filterQuery = buildMap {
        monthFilter?.let { put("month", it) }
        categoryFilter?.let { put("categoryId", it.toString()) }
        accountFilter?.let { put("accountId", it.toString()) }
        if (searchTerm.isNotEmpty()) put("q", searchTerm)
    }
    val transactionsResource = rememberResource("api/transactions", ListSerializer(TransactionDto.serializer()), filterQuery)
    val transactionsState = transactionsResource.state
    val accounts = accountsResource.state.valueOrNull.orEmpty()
    val transactions = transactionsState.valueOrNull.orEmpty()
    val categoriesResource = rememberResource("api/categories", ListSerializer(CategoryDto.serializer()))
    val categories = categoriesResource.state.valueOrNull.orEmpty()
    var editing by remember { mutableStateOf<TransactionDto?>(null) }
    var adding by remember { mutableStateOf<Direction?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    // Months the month filter offers: every month seen in a loaded list, so picking one does not remove the others.
    var knownMonths by remember { mutableStateOf<Set<String>>(emptySet()) }
    val filtered = searchTerm.isNotEmpty() || query.isNotBlank() || monthFilter != null || categoryFilter != null || accountFilter != null

    LaunchedEffect(transactions) { knownMonths = knownMonths + transactions.map { monthKey(it.date) } }
    // Edits make no sense offline: close the menu if the server goes away while it is open.
    LaunchedEffect(editsEnabled) { if (!editsEnabled) menuExpanded = false }

    val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
    val days = remember(transactions) { groupByDay(transactions) }
    val bargeld = accounts.firstOrNull { it.kind == AccountKind.CASH }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { LargeFlexibleTopAppBar(title = { Text(Destination.UMSAETZE.label) }, scrollBehavior = scrollBehavior) },
        floatingActionButton = {
            if (bargeld != null) {
                FloatingActionButtonMenu(
                    expanded = menuExpanded,
                    button = {
                        ToggleFloatingActionButton(
                            checked = menuExpanded,
                            onCheckedChange = { if (editsEnabled) menuExpanded = it },
                            modifier = if (editsEnabled) Modifier else Modifier.alpha(0.38f).semantics { disabled() },
                        ) {
                            Icon(if (checkedProgress > 0.5f) KontorIcons.Close else KontorIcons.Add, contentDescription = "Neuer Umsatz")
                        }
                    },
                ) {
                    FloatingActionButtonMenuItem(
                        onClick = { menuExpanded = false; adding = Direction.OUT },
                        icon = { Icon(KontorIcons.Remove, contentDescription = null) },
                        text = { Text("Ausgabe") },
                    )
                    FloatingActionButtonMenuItem(
                        onClick = { menuExpanded = false; adding = Direction.IN },
                        icon = { Icon(KontorIcons.Add, contentDescription = null) },
                        text = { Text("Einnahme") },
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OfflineMarker(transactionsState)
            if (transactionsState is DataState.Unavailable) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Server nicht erreichbar.", color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { scope.launch { transactionsResource.refresh(); accountsResource.refresh() } }) { Text("Erneut versuchen") }
                        if (onChangeServer != null) TextButton(onClick = onChangeServer) { Text("Server-Adresse ändern") }
                    }
                }
            } else if (transactionsState is DataState.Loading) {
                Text("Lädt …", Modifier.padding(16.dp))
            }
            // Bottom padding keeps the last Umsatz clear of the FAB.
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                item(key = "filters") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            query,
                            { query = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Suchen (Händler, Notiz)") },
                            singleLine = true,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterDropdown(
                                label = "Kategorie",
                                allLabel = "Alle Kategorien",
                                options = categories.map { it.id to it.name },
                                selected = categoryFilter,
                                onSelect = { categoryFilter = it },
                            )
                            FilterDropdown(
                                label = "Monat",
                                allLabel = "Alle Monate",
                                options = knownMonths.sortedDescending().map { it to formatMonthLabel(it) },
                                selected = monthFilter,
                                onSelect = { monthFilter = it },
                            )
                            FilterDropdown(
                                label = "Konto",
                                allLabel = "Alle Konten",
                                options = accounts.map { it.id to it.name },
                                selected = accountFilter,
                                onSelect = { accountFilter = it },
                            )
                            if (filtered) {
                                TextButton(onClick = { query = ""; monthFilter = null; categoryFilter = null; accountFilter = null }) {
                                    Text("Zurücksetzen")
                                }
                            }
                        }
                    }
                }
                if (transactions.isEmpty() && transactionsState !is DataState.Loading && transactionsState !is DataState.Unavailable) {
                    item(key = "empty") {
                        Text(
                            if (filtered) "Keine Umsätze für diese Auswahl." else "Noch keine Umsätze.",
                            Modifier.padding(16.dp),
                        )
                    }
                }
                days.forEach { day ->
                    stickyHeader(key = "day-${day.date}") {
                        Text(
                            formatDayLabel(day.date, today),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    items(day.transactions, key = { it.id }) { tx ->
                        ListItem(
                            modifier = Modifier.clickable { editing = tx },
                            headlineContent = { Text(tx.merchant) },
                            supportingContent = {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(listOfNotNull(accounts.firstOrNull { it.id == tx.accountId }?.name, tx.note).joinToString(" · "))
                                    AssistChip(
                                        onClick = { editing = tx },
                                        label = {
                                            val name = categories.firstOrNull { it.id == tx.categoryId }?.name ?: "Ohne Kategorie"
                                            Text(if (tx.suggested) "$name · Vorschlag" else name)
                                        },
                                    )
                                }
                            },
                            trailingContent = {
                                Text(
                                    formatEuro(tx.amountCents),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (tx.direction == Direction.OUT) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                                )
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                    }
                }
            }
        }
    }

    editing?.let { tx ->
        UmsatzDialog(
            tx = tx,
            accounts = accounts,
            categories = categories,
            onDismiss = { editing = null },
            onSave = { request ->
                layer.call { api.updateTransaction(tx.id, request) }
                layer.refreshAll()
                editing = null
            },
            onDelete = {
                layer.call { api.deleteTransaction(tx.id) }
                layer.refreshAll()
                editing = null
            },
        )
    }
    adding?.let { direction ->
        if (bargeld != null) {
            NewUmsatzDialog(
                account = bargeld,
                initialDirection = direction,
                onDismiss = { adding = null },
                onSave = { request ->
                    layer.call { api.createTransaction(request) }
                    layer.refreshAll()
                    adding = null
                },
            )
        }
    }
}

/** A filter chip that opens a menu of [options]; "alle" ([allLabel]) clears it. */
@Composable
private fun <T> FilterDropdown(label: String, allLabel: String, options: List<Pair<T, String>>, selected: T?, onSelect: (T?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected != null,
            onClick = { open = true },
            label = { Text(options.firstOrNull { it.first == selected }?.second ?: label) },
            trailingIcon = { Icon(KontorIcons.ArrowDropDown, contentDescription = null) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(allLabel) }, onClick = { onSelect(null); open = false })
            options.forEach { (value, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(value); open = false })
            }
        }
    }
}

/**
 * One Umsatz: Kategorie and Notiz can always be changed. Betrag, Datum, Händler and Konto only on a manual one; on an
 * imported one they are shown disabled, as the server rejects changing them. Delete asks for confirmation first.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UmsatzDialog(
    tx: TransactionDto,
    accounts: List<AccountDto>,
    categories: List<CategoryDto>,
    onDismiss: () -> Unit,
    onSave: suspend (UpdateTransactionRequest) -> Unit,
    onDelete: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val imported = tx.origin == Origin.EMAIL
    var categoryId by remember { mutableStateOf(tx.categoryId) }
    var note by remember { mutableStateOf(tx.note ?: "") }
    var direction by remember { mutableStateOf(tx.direction) }
    var amount by remember { mutableStateOf(formatEuro(abs(tx.amountCents)).removeSuffix(" €")) }
    var merchant by remember { mutableStateOf(tx.merchant) }
    var date by remember { mutableStateOf(formatGermanDate(tx.date)) }
    var accountId by remember { mutableStateOf(tx.accountId) }
    var error by remember { mutableStateOf<String?>(null) }
    val editsEnabled = LocalEditsEnabled.current
    var confirmDelete by remember { mutableStateOf(false) }

    fun fail(e: Throwable, fallback: String) {
        scope.launch { error = serverMessage(e) ?: fallback }
    }

    fun submit() {
        val categoryPart = UpdateTransactionRequest(categoryId = categoryId, clearCategory = categoryId == null, note = note.trim())
        if (imported) {
            scope.launch {
                try {
                    onSave(categoryPart)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    fail(e, "Speichern fehlgeschlagen. Server erreichbar?")
                }
            }
            return
        }
        val parsedDate = parseGermanOrIsoDate(date)
        val cents = parseEuroCents(amount)
        error = when {
            parsedDate == null -> "Datum bitte als TT.MM.JJJJ eingeben."
            cents == null || cents == 0L -> "Betrag bitte als Zahl eingeben, z. B. 12,50."
            merchant.isBlank() -> "Händler fehlt."
            else -> null
        }
        if (error != null) return
        scope.launch {
            try {
                onSave(categoryPart.copy(accountId = accountId, date = parsedDate, amountCents = cents, direction = direction, merchant = merchant.trim()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                fail(e, "Speichern fehlgeschlagen. Server erreichbar?")
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (imported) "Umsatz" else "Umsatz bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (imported) {
                    Text(
                        "Importierter Umsatz: Betrag, Datum, Händler und Konto stammen aus der Bank-E-Mail und sind gesperrt. Kategorie und Notiz lassen sich ändern.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = direction == Direction.OUT, onClick = { direction = Direction.OUT }, enabled = !imported && editsEnabled, label = { Text("Ausgabe") })
                    FilterChip(selected = direction == Direction.IN, onClick = { direction = Direction.IN }, enabled = !imported && editsEnabled, label = { Text("Einnahme") })
                }
                OutlinedTextField(amount, { amount = it }, enabled = !imported && editsEnabled, label = { Text("Betrag (EUR)") }, singleLine = true)
                OutlinedTextField(merchant, { merchant = it }, enabled = !imported && editsEnabled, label = { Text("Händler") }, singleLine = true)
                OutlinedTextField(date, { date = it }, enabled = !imported && editsEnabled, label = { Text("Datum") }, singleLine = true)
                Text("Konto", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    accounts.forEach { account ->
                        FilterChip(selected = accountId == account.id, onClick = { accountId = account.id }, enabled = !imported && editsEnabled, label = { Text(account.name) })
                    }
                }
                Text("Kategorie", style = MaterialTheme.typography.titleSmall)
                if (tx.suggested) Text("Vorschlag: Speichern bestätigt die Kategorie für diesen Händler.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = categoryId == null, onClick = { categoryId = null }, enabled = editsEnabled, label = { Text("Ohne Kategorie") })
                    categories.forEach { category ->
                        FilterChip(selected = categoryId == category.id, onClick = { categoryId = category.id }, enabled = editsEnabled, label = { Text(category.name) })
                    }
                }
                OutlinedTextField(note, { note = it }, label = { Text("Notiz") }, enabled = editsEnabled)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { confirmDelete = true }, enabled = editsEnabled) {
                    Text("Umsatz löschen", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = editsEnabled) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Umsatz löschen?") },
            text = {
                Text(
                    if (imported) "„${tx.merchant}“ wird dauerhaft gelöscht und kommt auch bei späteren Abrufen nicht zurück."
                    else "„${tx.merchant}“ wird dauerhaft gelöscht.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        try {
                            onDelete()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            confirmDelete = false
                            fail(e, "Löschen fehlgeschlagen. Server erreichbar?")
                        }
                    }
                }, enabled = editsEnabled) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun NewUmsatzDialog(
    account: AccountDto,
    initialDirection: Direction,
    onDismiss: () -> Unit,
    onSave: suspend (CreateTransactionRequest) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var date by remember { mutableStateOf(Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()) }
    var amount by remember { mutableStateOf("") }
    var direction by remember { mutableStateOf(initialDirection) }
    var merchant by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val parsedDate = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
        val cents = parseEuroCents(amount)
        error = when {
            parsedDate == null -> "Datum bitte als JJJJ-MM-TT eingeben."
            cents == null || cents == 0L -> "Betrag bitte als Zahl eingeben, z. B. 12,50."
            merchant.isBlank() -> "Händler fehlt."
            else -> null
        }
        if (error != null) return
        scope.launch {
            try {
                onSave(CreateTransactionRequest(account.id, parsedDate!!, cents!!, direction, merchant.trim(), note.trim().ifEmpty { null }))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = "Speichern fehlgeschlagen. Server erreichbar?"
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Neuer Umsatz") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Konto: ${account.name}")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = direction == Direction.OUT, onClick = { direction = Direction.OUT }, label = { Text("Ausgabe") })
                    FilterChip(selected = direction == Direction.IN, onClick = { direction = Direction.IN }, label = { Text("Einnahme") })
                }
                OutlinedTextField(amount, { amount = it }, label = { Text("Betrag (EUR)") }, singleLine = true)
                OutlinedTextField(merchant, { merchant = it }, label = { Text("Händler") }, singleLine = true)
                OutlinedTextField(date, { date = it }, label = { Text("Datum") }, singleLine = true)
                OutlinedTextField(note, { note = it }, label = { Text("Notiz (optional)") })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = LocalEditsEnabled.current) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
