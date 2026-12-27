package kontor.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kontor.core.Account
import kontor.core.AccountKind
import kontor.core.Category
import kontor.core.CreateTransactionRequest
import kontor.core.DayGroup
import kontor.core.Destination
import kontor.core.Direction
import kontor.core.Origin
import kontor.core.Transaction
import kontor.core.UmsatzFormCheck
import kontor.core.UmsatzFormField
import kontor.core.UpdateTransactionRequest
import kontor.core.checkUmsatzForm
import kontor.core.formatDayLabel
import kontor.core.formatEuro
import kontor.core.formatGermanDate
import kontor.core.formatMonthLabel
import kontor.core.formatOriginalAmount
import kontor.core.formatSignedEuro
import kontor.core.groupByDay
import kontor.core.monthKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.math.abs
import kotlin.time.Clock

/** What Umsätze shows, prepared off the main thread. [days] holds the Transactions grouped by day, newest first. */
private data class TransactionList(val days: List<DayGroup>) {
    val months: Set<String> = days.mapTo(LinkedHashSet()) { monthKey(it.date) }
}

private val EmptyTransactionList = TransactionList(emptyList())

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UmsaetzeScreen() {
    val scope = rememberCoroutineScope()
    val container = LocalKontor.current
    val accountsQuery = rememberKontorQuery { service.accounts() }
    val categoriesQuery = rememberKontorQuery { service.categories() }
    var query by remember { mutableStateOf("") }
    var monthFilter by remember { mutableStateOf<String?>(null) }
    var categoryFilter by remember { mutableStateOf<Long?>(null) }
    var accountFilter by remember { mutableStateOf<Long?>(null) }
    var searchTerm by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        if (query.isNotEmpty()) delay(150)
        searchTerm = query.trim()
    }
    val transactionsQuery = rememberKontorQuery(monthFilter, categoryFilter, accountFilter, searchTerm) {
        val transactions = service.transactions(
            month = monthFilter,
            categoryId = categoryFilter,
            accountId = accountFilter,
            query = searchTerm.takeIf { it.isNotEmpty() },
        )
        TransactionList(groupByDay(transactions))
    }
    val accounts = accountsQuery.value.orEmpty()
    val list = transactionsQuery.value ?: EmptyTransactionList
    val categories = categoriesQuery.value.orEmpty()
    val categoryNames = remember(categories) { categories.associate { it.id to it.name } }
    val accountNames = remember(accounts) { accounts.associate { it.id to it.name } }
    var editing by remember { mutableStateOf<Transaction?>(null) }
    var adding by remember { mutableStateOf<Direction?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var knownMonths by remember { mutableStateOf<Set<String>>(emptySet()) }
    val filtered = searchTerm.isNotEmpty() || query.isNotBlank() || monthFilter != null || categoryFilter != null || accountFilter != null

    LaunchedEffect(list) { knownMonths = knownMonths + list.months }
    BackHandler(enabled = menuExpanded) { menuExpanded = false }

    val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
    val categoryOptions = remember(categories) { categories.map { it.id to it.name } }
    val monthOptions = remember(knownMonths) { knownMonths.sortedDescending().map { it to formatMonthLabel(it) } }
    val accountOptions = remember(accounts) { accounts.map { it.id to it.name } }
    val bargeld = accounts.firstOrNull { it.kind == AccountKind.CASH }
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    var refreshing by remember { mutableStateOf(false) }
    var scrollTo by remember { mutableStateOf<Long?>(null) }

    fun refresh() {
        if (refreshing) return
        refreshing = true
        scope.launch {
            val result = container.refreshTransactions()
            refreshing = false
            val message = buildList {
                result.pull?.transactions?.takeIf { it > 0 }?.let { add(if (it == 1) "1 neuer Umsatz" else "$it neue Umsätze") }
                result.pull?.unreadable?.takeIf { it > 0 }?.let { add("$it zum Prüfen") }
                result.categorized.takeIf { it > 0 }?.let { add(if (it == 1) "1 Umsatz kategorisiert" else "$it Umsätze kategorisiert") }
            }.joinToString(" · ").ifEmpty {
                result.pullError ?: "Umsätze aktualisiert"
            }
            snackbarHostState.showSnackbar(message)
        }
    }
    LaunchedEffect(monthFilter, categoryFilter, accountFilter, searchTerm) { scrollTo = null }
    LaunchedEffect(scrollTo, list) {
        val target = scrollTo ?: return@LaunchedEffect
        val dayIndex = list.days.indexOfFirst { day -> day.transactions.any { it.id == target } }
        if (dayIndex < 0) return@LaunchedEffect
        scrollTo = null
        listState.animateScrollToItem(2 * dayIndex)
    }

    KontorScreen(
        title = Destination.UMSAETZE.label,
        bottomPadding = 112.dp,
        listState = listState,
        snackbarHostState = snackbarHostState,
        refreshing = refreshing,
        onRefresh = ::refresh,
        floatingActionButton = {
            if (bargeld != null) {
                FloatingActionButtonMenu(
                    expanded = menuExpanded,
                    button = {
                        ToggleFloatingActionButton(
                            checked = menuExpanded,
                            onCheckedChange = { menuExpanded = it },
                            containerColor = ToggleFloatingActionButtonDefaults.containerColor(),
                        ) {
                            val icon by remember { derivedStateOf { if (checkedProgress > 0.5f) KontorIcons.Close else KontorIcons.Add } }
                            Icon(
                                icon,
                                contentDescription = "Neuer Umsatz",
                                modifier = Modifier.animateIcon({ checkedProgress }, color = ToggleFloatingActionButtonDefaults.iconColor()),
                            )
                        }
                    },
                ) {
                    FloatingActionButtonMenuItem(
                        onClick = { menuExpanded = false; adding = Direction.OUT },
                        icon = { Icon(KontorIcons.TrendingDown, contentDescription = null) },
                        text = { Text("Ausgabe") },
                    )
                    FloatingActionButtonMenuItem(
                        onClick = { menuExpanded = false; adding = Direction.IN },
                        icon = { Icon(KontorIcons.TrendingUp, contentDescription = null) },
                        text = { Text("Einnahme") },
                    )
                }
            }
        },
        header = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchField(query, onQuery = { query = it })
                Row(
                    Modifier.bleedHorizontally(16.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (filtered) {
                        AssistChip(
                            onClick = { query = ""; monthFilter = null; categoryFilter = null; accountFilter = null },
                            label = { Text("Zurücksetzen") },
                            leadingIcon = { Icon(KontorIcons.Close, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                            shape = CircleShape,
                        )
                    }
                    FilterDropdown(
                        label = "Kategorie",
                        allLabel = "Alle Kategorien",
                        options = categoryOptions,
                        selected = categoryFilter,
                        onSelect = { categoryFilter = it },
                    )
                    FilterDropdown(
                        label = "Monat",
                        allLabel = "Alle Monate",
                        options = monthOptions,
                        selected = monthFilter,
                        onSelect = { monthFilter = it },
                    )
                    FilterDropdown(
                        label = "Konto",
                        allLabel = "Alle Konten",
                        options = accountOptions,
                        selected = accountFilter,
                        onSelect = { accountFilter = it },
                    )
                }
            }
        },
    ) {
        when {
            transactionsQuery.loading && transactionsQuery.value == null -> item(key = "state", contentType = "state") { LoadingBlock() }
            list.days.isEmpty() -> item(key = "state", contentType = "state") {
                if (filtered) {
                    StatusBlock(
                        icon = KontorIcons.Search,
                        title = "Nichts gefunden",
                        text = "Keine Umsätze für diese Auswahl.",
                        shape = MaterialShapes.Clover4Leaf,
                    )
                } else {
                    StatusBlock(
                        icon = KontorIcons.Inbox,
                        title = "Noch keine Umsätze",
                        text = "Sie erscheinen nach dem ersten Abruf des Postfachs.",
                    )
                }
            }
        }
        // One item per day, not per row: a day is short, and measured scrolling is a quarter cheaper this way.
        list.days.forEach { day ->
            item(key = "day-${day.date}", contentType = "day") {
                DayHeader(formatDayLabel(day.date, today), day.transactions.sumOf { it.amountCents })
            }
            item(key = "group-${day.date}", contentType = "group") {
                SegmentedGroup(day.transactions, Modifier.animateItem()) { tx, shapes ->
                    TransactionRow(
                        tx = tx,
                        categoryName = tx.categoryId?.let { categoryNames[it] },
                        accountName = accountNames[tx.accountId],
                        shapes = shapes,
                        onClick = { editing = tx },
                    )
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
                container.service.updateTransaction(tx.id, request)
                container.notifyChanged()
                withContext(Dispatchers.Main) { editing = null }
            },
            onDelete = {
                container.service.deleteTransaction(tx.id)
                container.notifyChanged()
                withContext(Dispatchers.Main) { editing = null }
                scope.launch { snackbarHostState.showSnackbar("Umsatz gelöscht") }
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
                    val created = container.service.createTransaction(request)
                    container.notifyChanged()
                    withContext(Dispatchers.Main) {
                        adding = null
                        scrollTo = created.id
                    }
                    scope.launch { snackbarHostState.showSnackbar("Umsatz gespeichert") }
                },
            )
        }
    }
}

private fun Modifier.bleedHorizontally(by: Dp) = layout { measurable, constraints ->
    val extra = by.roundToPx()
    val width = constraints.maxWidth + 2 * extra
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    var tapped by remember { mutableStateOf(false) }
    val inputModeManager = LocalInputModeManager.current
    TextField(
        query,
        onQuery,
        modifier = Modifier.fillMaxWidth()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    tapped = true
                }
            }
            .focusProperties { canFocus = tapped || inputModeManager.inputMode == InputMode.Keyboard }
            .onFocusChanged { if (!it.isFocused) tapped = false },
        placeholder = { Text("Händler oder Notiz suchen") },
        leadingIcon = { Icon(KontorIcons.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(KontorIcons.Close, contentDescription = "Suche leeren") }
        },
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.groupColor,
            unfocusedContainerColor = MaterialTheme.colorScheme.groupColor,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TransactionRow(
    tx: Transaction,
    categoryName: String?,
    accountName: String?,
    shapes: ListItemShapes,
    onClick: () -> Unit,
) {
    SegmentedListItem(
        onClick = onClick,
        shapes = shapes,
        colors = groupRowColors(),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = { NameAvatar(tx.merchant, AvatarKind.MERCHANT) },
        supportingContent = {
            val details = remember(tx, categoryName, accountName) {
                listOfNotNull(
                    categoryName,
                    accountName,
                    tx.originalAmount?.let { "Original ${formatOriginalAmount(it)}" },
                    tx.note,
                ).joinToString(" · ")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (categoryName == null) CategoryTag(null)
                Text(details, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        trailingContent = { AmountText(tx.amountCents, tx.direction) },
    ) {
        Text(tx.merchant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DayHeader(label: String, netCents: Long) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.pageColor).padding(start = 4.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
        Text(signedEuro(netCents), style = MaterialTheme.typography.labelLarge.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AmountText(amountCents: Long, direction: Direction) {
    Text(
        signedEuro(amountCents),
        style = MaterialTheme.typography.titleMediumEmphasized.tabular,
        color = if (direction == Direction.IN) MaterialTheme.colorScheme.incomeColor else MaterialTheme.colorScheme.onSurface,
    )
}

internal fun signedEuro(cents: Long) = formatSignedEuro(cents)

@Composable
internal fun CategoryTag(name: String?) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = if (name != null) {
        colors.secondaryContainer to colors.onSecondaryContainer
    } else {
        colors.surfaceContainerHighest to colors.onSurfaceVariant
    }
    Surface(shape = CircleShape, color = container, contentColor = content) {
        Row(
            Modifier.padding(start = 8.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(KontorIcons.Label, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(
                name ?: "Ohne Kategorie",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun <T> FilterDropdown(label: String, allLabel: String, options: List<Pair<T, String>>, selected: T?, onSelect: (T?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected != null,
            onClick = { open = true },
            label = { Text(options.firstOrNull { it.first == selected }?.second ?: label) },
            leadingIcon = if (selected != null) {
                { Icon(KontorIcons.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
            } else {
                null
            },
            trailingIcon = { Icon(KontorIcons.ArrowDropDown, contentDescription = null) },
            shape = CircleShape,
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.large) {
            DropdownMenuItem(text = { Text(allLabel) }, onClick = { onSelect(null); open = false })
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = { onSelect(value); open = false },
                    trailingIcon = if (value == selected) {
                        { Icon(KontorIcons.Check, contentDescription = null) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
internal fun DirectionChoice(direction: Direction, onSelect: (Direction) -> Unit, enabled: Boolean = true) {
    ConnectedChoice(
        listOf(Choice(Direction.OUT, "Ausgabe", KontorIcons.TrendingDown), Choice(Direction.IN, "Einnahme", KontorIcons.TrendingUp)),
        selected = direction,
        onSelect = onSelect,
        enabled = enabled,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AccountChoice(accounts: List<Account>, accountId: Long, onSelect: (Long) -> Unit, enabled: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Konto", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ConnectedChoice(accounts.map { Choice(it.id, it.name) }, selected = accountId, onSelect = onSelect, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UmsatzDialog(
    tx: Transaction,
    accounts: List<Account>,
    categories: List<Category>,
    onDismiss: () -> Unit,
    onSave: suspend (UpdateTransactionRequest) -> Unit,
    onDelete: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val imported = tx.origin == Origin.EMAIL
    var categoryId by remember { mutableStateOf(tx.categoryId) }
    var categoryException by remember { mutableStateOf(tx.categoryException) }
    var note by remember { mutableStateOf(tx.note ?: "") }
    var direction by remember { mutableStateOf(tx.direction) }
    var amount by remember { mutableStateOf(formatEuro(abs(tx.amountCents)).removeSuffix(" €")) }
    var merchant by remember { mutableStateOf(tx.merchant) }
    var date by remember { mutableStateOf(formatGermanDate(tx.date)) }
    var accountId by remember { mutableStateOf(tx.accountId) }
    var originalAmount by remember { mutableStateOf(tx.originalAmount?.let { formatOriginalAmount(it).substringBeforeLast(' ') } ?: "") }
    var originalCurrency by remember { mutableStateOf(tx.originalAmount?.currency ?: "") }
    var invalid by remember { mutableStateOf<UmsatzFormCheck.Invalid?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val noteFocus = remember { FocusRequester() }

    fun submit() {
        val categoryPart = UpdateTransactionRequest(
            categoryId = categoryId, clearCategory = categoryId == null, note = note.trim(), categoryException = categoryException,
        )
        if (imported) {
            scope.launch { error = runKontorAction { onSave(categoryPart) } }
            return
        }
        val fields = when (val check = checkUmsatzForm(date, merchant, amount, originalAmount, originalCurrency)) {
            is UmsatzFormCheck.Invalid -> { invalid = check; return }
            is UmsatzFormCheck.Valid -> check.fields
        }
        invalid = null
        error = null
        val request = categoryPart.copy(
            accountId = accountId, date = fields.date, amountCents = fields.amountCents, direction = direction, merchant = fields.merchant,
            originalAmount = fields.originalAmount, clearOriginalAmount = fields.originalAmount == null && tx.originalAmount != null,
        )
        scope.launch { error = runKontorAction { onSave(request) } }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { NameAvatar(tx.merchant, AvatarKind.MERCHANT, size = 56.dp) },
        title = { DialogTitle(if (imported) tx.merchant else "Umsatz bearbeiten", maxLines = 2) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (imported) {
                    AmountHeadline(
                        signedEuro(tx.amountCents),
                        listOfNotNull(formatGermanDate(tx.date), accounts.firstOrNull { it.id == tx.accountId }?.name).joinToString(" · "),
                    )
                    Text(
                        "Betrag, Datum, Händler und Konto stammen aus der Bank-E-Mail und sind gesperrt. Kategorie und Notiz lassen sich ändern.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    DirectionChoice(direction, { direction = it })
                    AmountField(
                        amount, { amount = it; invalid = invalid.without(UmsatzFormField.AMOUNT) },
                        error = invalid.on(UmsatzFormField.AMOUNT),
                    )
                    MerchantField(
                        merchant, { merchant = it; invalid = invalid.without(UmsatzFormField.MERCHANT) },
                        error = invalid.on(UmsatzFormField.MERCHANT),
                    )
                    DateField(
                        date, { date = it; invalid = invalid.without(UmsatzFormField.DATE) },
                        error = invalid.on(UmsatzFormField.DATE),
                    )
                    OriginalAmountFields(
                        originalAmount, { originalAmount = it; invalid = invalid.without(UmsatzFormField.ORIGINAL_AMOUNT) },
                        originalCurrency, { originalCurrency = it; invalid = invalid.without(UmsatzFormField.ORIGINAL_CURRENCY) },
                        invalid = invalid, onCurrencyNext = { noteFocus.requestFocus() },
                    )
                    AccountChoice(accounts, accountId, { accountId = it })
                }
                Text("Kategorie", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CategoryChips(categories, categoryId, { categoryId = it }, allowNone = true)
                CategoryExceptionSwitch(categoryException, { categoryException = it })
                NoteField(note, { note = it }, Modifier.focusRequester(noteFocus))
                DialogStatus(error)
                OutlinedButton(
                    onClick = { confirmDelete = true },
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(KontorIcons.Delete, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Umsatz löschen")
                }
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit) },
        dismissButton = { CancelButton(onDismiss) },
    )

    if (confirmDelete) {
        KontorDialog(
            onDismissRequest = { confirmDelete = false },
            icon = { Icon(KontorIcons.Delete, contentDescription = null) },
            iconContentColor = MaterialTheme.colorScheme.error,
            title = { DialogTitle("Umsatz löschen?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (imported) "„${tx.merchant}“ wird dauerhaft gelöscht und kommt auch bei späteren Abrufen nicht zurück."
                        else "„${tx.merchant}“ wird dauerhaft gelöscht.",
                    )
                }
            },
            confirmButton = {
                ConfirmButton("Löschen", destructive = true, onClick = {
                    scope.launch {
                        runKontorAction("Löschen fehlgeschlagen.") { onDelete() }?.let { message ->
                            confirmDelete = false
                            error = message
                        }
                    }
                })
            },
            dismissButton = { CancelButton { confirmDelete = false } },
        )
    }
}

/** Keeps the chosen Kategorie on this one Umsatz, so the Händler-Kategorie neither learns from it nor changes it. */
@Composable
private fun CategoryExceptionSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Ausnahme", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Kategorie gilt nur für diesen Umsatz, nicht für andere Umsätze dieses Händlers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CategoryChips(
    categories: List<Category>,
    selected: Long?,
    onSelect: (Long?) -> Unit,
    enabled: Boolean = true,
    allowNone: Boolean = false,
) {
    @Composable
    fun chip(id: Long?, name: String) {
        val isSelected = selected == id
        FilterChip(
            selected = isSelected,
            onClick = { onSelect(id) },
            enabled = enabled,
            label = { Text(name) },
            leadingIcon = if (isSelected) {
                { Icon(KontorIcons.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
            } else {
                null
            },
            shape = CircleShape,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (allowNone) chip(null, "Ohne Kategorie")
        categories.forEach { chip(it.id, it.name) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NewUmsatzDialog(
    account: Account,
    initialDirection: Direction,
    onDismiss: () -> Unit,
    onSave: suspend (CreateTransactionRequest) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var date by remember { mutableStateOf(formatGermanDate(Clock.System.todayIn(TimeZone.currentSystemDefault()))) }
    var amount by remember { mutableStateOf("") }
    var direction by remember { mutableStateOf(initialDirection) }
    var merchant by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var originalAmount by remember { mutableStateOf("") }
    var originalCurrency by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf<UmsatzFormCheck.Invalid?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val fields = when (val check = checkUmsatzForm(date, merchant, amount, originalAmount, originalCurrency)) {
            is UmsatzFormCheck.Invalid -> { invalid = check; return }
            is UmsatzFormCheck.Valid -> check.fields
        }
        invalid = null
        error = null
        val request = CreateTransactionRequest(
            account.id, fields.date, fields.amountCents!!, direction, fields.merchant, note.trim().ifEmpty { null }, fields.originalAmount,
        )
        scope.launch { error = runKontorAction { onSave(request) } }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = {
            ShapeIcon(
                MaterialShapes.Cookie9Sided.toShape(),
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer,
                icon = if (direction == Direction.IN) KontorIcons.TrendingUp else KontorIcons.TrendingDown,
                size = 56.dp,
            )
        },
        title = { DialogTitle("Neuer Umsatz") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Konto ${account.name}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DirectionChoice(direction, { direction = it })
                AmountField(amount, { amount = it; invalid = invalid.without(UmsatzFormField.AMOUNT) }, error = invalid.on(UmsatzFormField.AMOUNT))
                MerchantField(
                    merchant, { merchant = it; invalid = invalid.without(UmsatzFormField.MERCHANT) }, error = invalid.on(UmsatzFormField.MERCHANT),
                )
                DateField(date, { date = it; invalid = invalid.without(UmsatzFormField.DATE) }, error = invalid.on(UmsatzFormField.DATE))
                OriginalAmountFields(
                    originalAmount, { originalAmount = it; invalid = invalid.without(UmsatzFormField.ORIGINAL_AMOUNT) },
                    originalCurrency, { originalCurrency = it; invalid = invalid.without(UmsatzFormField.ORIGINAL_CURRENCY) },
                    invalid = invalid,
                )
                NoteField(note, { note = it })
                DialogStatus(error)
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit) },
        dismissButton = { CancelButton(onDismiss) },
    )
}
