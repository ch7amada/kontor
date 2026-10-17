package kontor.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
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
import kontor.shared.CategoryDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.DataState
import kontor.shared.Destination
import kontor.shared.Direction
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kontor.shared.formatDayLabel
import kontor.shared.formatEuro
import kontor.shared.formatGermanDate
import kontor.shared.groupByDay
import kontor.shared.parseEuroCents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlinx.serialization.builtins.ListSerializer
import kotlin.time.Clock

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
fun UmsaetzeScreen(api: KontorApi, onChangeServer: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    val layer = LocalDataLayer.current
    val editsEnabled = LocalEditsEnabled.current
    val accountsResource = rememberResource("api/accounts", ListSerializer(AccountDto.serializer()))
    val transactionsResource = rememberResource("api/transactions", ListSerializer(TransactionDto.serializer()))
    val transactionsState = transactionsResource.state
    val accounts = accountsResource.state.valueOrNull.orEmpty()
    val transactions = transactionsState.valueOrNull.orEmpty()
    val categoriesResource = rememberResource("api/categories", ListSerializer(CategoryDto.serializer()))
    val categories = categoriesResource.state.valueOrNull.orEmpty()
    var editing by remember { mutableStateOf<TransactionDto?>(null) }
    var adding by remember { mutableStateOf<Direction?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }

    // Edits make no sense offline: close the menu if the server goes away while it is open.
    LaunchedEffect(editsEnabled) { if (!editsEnabled) menuExpanded = false }

    val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
    val days = remember(transactions) { groupByDay(transactions) }
    val bargeld = accounts.firstOrNull { it.name == "Bargeld" }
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
            } else if (transactions.isEmpty()) {
                Text("Noch keine Umsätze.", Modifier.padding(16.dp))
            }
            // Bottom padding keeps the last Umsatz clear of the FAB.
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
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
        UmsatzDetailsDialog(
            tx = tx,
            accountName = accounts.firstOrNull { it.id == tx.accountId }?.name,
            categories = categories,
            onDismiss = { editing = null },
            onSave = { request ->
                layer.call { api.updateTransaction(tx.id, request) }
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

/** Details of one Umsatz: pick its Kategorie and edit the Notiz. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UmsatzDetailsDialog(
    tx: TransactionDto,
    accountName: String?,
    categories: List<CategoryDto>,
    onDismiss: () -> Unit,
    onSave: suspend (UpdateTransactionRequest) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var categoryId by remember { mutableStateOf(tx.categoryId) }
    var note by remember { mutableStateOf(tx.note ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    val editsEnabled = LocalEditsEnabled.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx.merchant) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(listOfNotNull(formatEuro(tx.amountCents), accountName, formatGermanDate(tx.date)).joinToString(" · "))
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
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    try {
                        onSave(UpdateTransactionRequest(categoryId, note.trim().ifEmpty { null }))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        error = "Speichern fehlgeschlagen. Server erreichbar?"
                    }
                }
            }, enabled = editsEnabled) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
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
