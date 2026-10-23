package kontor.app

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
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import kontor.shared.UmsatzFormCheck
import kontor.shared.UmsatzFormField
import kontor.shared.UpdateTransactionRequest
import kontor.shared.checkUmsatzForm
import kontor.shared.formatDayLabel
import kontor.shared.formatEuro
import kontor.shared.formatGermanDate
import kontor.shared.formatMonthLabel
import kontor.shared.formatOriginalAmount
import kontor.shared.groupByDay
import kontor.shared.monthKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlinx.serialization.builtins.ListSerializer
import kotlin.math.abs
import kotlin.time.Clock

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalComposeUiApi::class)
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
    val categoryNames = remember(categories) { categories.associate { it.id to it.name } }
    val accountNames = remember(accounts) { accounts.associate { it.id to it.name } }
    var editing by remember { mutableStateOf<TransactionDto?>(null) }
    var adding by remember { mutableStateOf<Direction?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    // Months the month filter offers: every month seen in a loaded list, so picking one does not remove the others.
    var knownMonths by remember { mutableStateOf<Set<String>>(emptySet()) }
    val filtered = searchTerm.isNotEmpty() || query.isNotBlank() || monthFilter != null || categoryFilter != null || accountFilter != null

    LaunchedEffect(transactions) { knownMonths = knownMonths + transactions.map { monthKey(it.date) } }
    // Edits make no sense offline: close the menu if the server goes away while it is open.
    LaunchedEffect(editsEnabled) { if (!editsEnabled) menuExpanded = false }
    // Back (Android) and Escape (web) close the open menu instead of leaving Umsätze.
    BackHandler(enabled = menuExpanded) { menuExpanded = false }

    val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
    val days = remember(transactions) { groupByDay(transactions) }
    val bargeld = accounts.firstOrNull { it.kind == AccountKind.CASH }
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    // A new Umsatz to scroll to once the reloaded list has it; dropped when the filters change (it may not match them).
    var scrollTo by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(filterQuery) { scrollTo = null }
    LaunchedEffect(scrollTo, days) {
        val target = scrollTo ?: return@LaunchedEffect
        val dayIndex = days.indexOfFirst { day -> day.transactions.any { it.id == target } }
        if (dayIndex < 0) return@LaunchedEffect
        scrollTo = null
        // Each day is its header plus its group; scrolling to the header keeps the day's label in view above the new row.
        listState.animateScrollToItem(2 * dayIndex)
    }

    KontorScreen(
        title = Destination.UMSAETZE.label,
        // Keeps the last Umsatz clear of the FAB.
        bottomPadding = 112.dp,
        listState = listState,
        snackbarHostState = snackbarHostState,
        floatingActionButton = {
            if (bargeld != null) {
                FloatingActionButtonMenu(
                    expanded = menuExpanded,
                    button = {
                        // Offline: the M3 disabled tint (onSurface 12 % on the surface, made opaque so the list does not
                        // show through) with a 38 % icon; the button has no enabled parameter of its own.
                        val colors = MaterialTheme.colorScheme
                        val disabledContainer = colors.onSurface.copy(alpha = 0.12f).compositeOver(colors.surface)
                        val enabledContainer = ToggleFloatingActionButtonDefaults.containerColor()
                        ToggleFloatingActionButton(
                            checked = menuExpanded,
                            onCheckedChange = { if (editsEnabled) menuExpanded = it },
                            modifier = if (editsEnabled) Modifier else Modifier.semantics { disabled() },
                            containerColor = if (editsEnabled) enabledContainer else { _ -> disabledContainer },
                        ) {
                            Icon(
                                if (checkedProgress > 0.5f) KontorIcons.Close else KontorIcons.Add,
                                contentDescription = "Neuer Umsatz",
                                modifier = Modifier.animateIcon(
                                    { checkedProgress },
                                    color = if (editsEnabled) ToggleFloatingActionButtonDefaults.iconColor() else { _ -> colors.onSurface.copy(alpha = 0.38f) },
                                ),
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
        offline = transactionsState,
        header = {
            // Pinned under the top app bar, so search and filters stay at hand while the list scrolls.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchField(query, onQuery = { query = it })
                // The chips scroll edge to edge; at rest they line up with the 16dp side padding.
                Row(
                    Modifier.bleedHorizontally(16.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // First, so it is in view whenever there is something to reset.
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
                }
            }
        },
    ) {
        when {
            transactionsState is DataState.Unavailable -> item(key = "state") {
                UnavailableBlock(
                    onRetry = { scope.launch { transactionsResource.refresh(); accountsResource.refresh() } },
                    onChangeServer = onChangeServer,
                )
            }
            transactionsState is DataState.Loading && transactions.isEmpty() -> item(key = "state") { LoadingBlock() }
            transactions.isEmpty() -> item(key = "state") {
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
        days.forEach { day ->
            item(key = "day-${day.date}") {
                DayHeader(formatDayLabel(day.date, today), day.transactions.sumOf { it.amountCents })
            }
            item(key = "group-${day.date}") {
                SegmentedGroup(day.transactions, Modifier.animateItem()) { tx, shapes ->
                    SegmentedListItem(
                        onClick = { editing = tx },
                        shapes = shapes,
                        colors = groupRowColors(),
                        verticalAlignment = Alignment.CenterVertically,
                        leadingContent = { NameAvatar(tx.merchant) },
                        supportingContent = {
                            // One line: the Kategorie as plain text when it is settled; as a tag only when it needs
                            // attention (a Vorschlag, or none yet).
                            val categoryName = tx.categoryId?.let { categoryNames[it] }
                            val settled = categoryName != null && !tx.suggested
                            val details = listOfNotNull(
                                categoryName.takeIf { settled },
                                accountNames[tx.accountId],
                                tx.originalAmount?.let { "Original ${formatOriginalAmount(it)}" },
                                tx.note,
                            ).joinToString(" · ")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (!settled) CategoryTag(categoryName, suggested = tx.suggested)
                                Text(details, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        },
                        trailingContent = { AmountText(tx.amountCents, tx.direction) },
                    ) {
                        Text(tx.merchant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                // The screen's scope: the dialog's own ends with the dialog.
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
                    val created = layer.call { api.createTransaction(request) }
                    layer.refreshAll()
                    adding = null
                    scrollTo = created.id
                    scope.launch { snackbarHostState.showSnackbar("Umsatz gespeichert") }
                },
            )
        }
    }
}

/** Widens a row by [by] on both sides, past the list's side padding, so its scrolling content reaches the edges. */
private fun Modifier.bleedHorizontally(by: Dp) = layout { measurable, constraints ->
    val extra = by.roundToPx()
    val width = constraints.maxWidth + 2 * extra
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

/** The pill-shaped search field above the list. */
@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    // Only a tap (or keyboard navigation) may focus the search: when a dialog or the FAB menu closes, the window hands
    // focus back to the first focusable it finds, which is this field, and the keyboard would pop up unasked.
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
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

/** The label of one day ("Heute", "Montag, 12. Oktober") with the day's net sum. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DayHeader(label: String, netCents: Long) {
    Row(
        // End padding matches the list items' trailing inset, so the day sum lines up with the row amounts.
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(start = 4.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
        Text(signedEuro(netCents), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** An amount with an explicit "+" on income, which also gets the primary color. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AmountText(amountCents: Long, direction: Direction) {
    Text(
        signedEuro(amountCents),
        style = MaterialTheme.typography.titleMediumEmphasized,
        color = if (direction == Direction.IN) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
    )
}

internal fun signedEuro(cents: Long) = if (cents > 0) "+" + formatEuro(cents) else formatEuro(cents)

/** The Kategorie of an Umsatz as a small pill; a Vorschlag is tertiary with a sparkle. */
@Composable
internal fun CategoryTag(name: String?, suggested: Boolean) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when {
        suggested -> colors.tertiaryContainer to colors.onTertiaryContainer
        name != null -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.surfaceContainerHighest to colors.onSurfaceVariant
    }
    Surface(shape = CircleShape, color = container, contentColor = content) {
        Row(
            Modifier.padding(start = 8.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(if (suggested) KontorIcons.AutoAwesome else KontorIcons.Label, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(
                (name ?: "Ohne Kategorie") + if (suggested) " · Vorschlag" else "",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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

/** Ausgabe or Einnahme, as a connected button group. */
@Composable
internal fun DirectionChoice(direction: Direction, onSelect: (Direction) -> Unit, enabled: Boolean = true) {
    ConnectedChoice(
        listOf(Choice(Direction.OUT, "Ausgabe", KontorIcons.TrendingDown), Choice(Direction.IN, "Einnahme", KontorIcons.TrendingUp)),
        selected = direction,
        onSelect = onSelect,
        enabled = enabled,
    )
}

/** Which Konto, as a connected button group (there are only a few). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AccountChoice(accounts: List<AccountDto>, accountId: Long, onSelect: (Long) -> Unit, enabled: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Konto", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ConnectedChoice(accounts.map { Choice(it.id, it.name) }, selected = accountId, onSelect = onSelect, enabled = enabled)
    }
}

/**
 * One Umsatz: Kategorie and Notiz can always be changed. Betrag, Datum, Händler and Konto only on a manual one; on an
 * imported one they are shown disabled, as the server rejects changing them. Delete asks for confirmation first.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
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
    var originalAmount by remember { mutableStateOf(tx.originalAmount?.let { formatOriginalAmount(it).substringBeforeLast(' ') } ?: "") }
    var originalCurrency by remember { mutableStateOf(tx.originalAmount?.currency ?: "") }
    // A field's problem is shown on that field; [error] is only what the server said.
    var invalid by remember { mutableStateOf<UmsatzFormCheck.Invalid?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val editsEnabled = LocalEditsEnabled.current
    var confirmDelete by remember { mutableStateOf(false) }
    // Konto and Kategorie sit between the Währung and the Notiz, so "Next" jumps over them.
    val noteFocus = remember { FocusRequester() }

    fun submit() {
        val categoryPart = UpdateTransactionRequest(categoryId = categoryId, clearCategory = categoryId == null, note = note.trim())
        if (imported) {
            scope.launch { error = writeError(SAVE_FAILED) { onSave(categoryPart) } }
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
        scope.launch { error = writeError(SAVE_FAILED) { onSave(request) } }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { NameAvatar(tx.merchant, size = 56.dp) },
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
                    DirectionChoice(direction, { direction = it }, enabled = editsEnabled)
                    AmountField(
                        amount, { amount = it; invalid = invalid.without(UmsatzFormField.AMOUNT) },
                        enabled = editsEnabled, error = invalid.on(UmsatzFormField.AMOUNT),
                    )
                    MerchantField(
                        merchant, { merchant = it; invalid = invalid.without(UmsatzFormField.MERCHANT) },
                        enabled = editsEnabled, error = invalid.on(UmsatzFormField.MERCHANT),
                    )
                    DateField(
                        date, { date = it; invalid = invalid.without(UmsatzFormField.DATE) },
                        enabled = editsEnabled, error = invalid.on(UmsatzFormField.DATE),
                    )
                    // Kept for reference only; imported Umsätze have none (the bank email reports EUR).
                    OriginalAmountFields(
                        originalAmount, { originalAmount = it; invalid = invalid.without(UmsatzFormField.ORIGINAL_AMOUNT) },
                        originalCurrency, { originalCurrency = it; invalid = invalid.without(UmsatzFormField.ORIGINAL_CURRENCY) },
                        enabled = editsEnabled, invalid = invalid, onCurrencyNext = { noteFocus.requestFocus() },
                    )
                    AccountChoice(accounts, accountId, { accountId = it }, enabled = editsEnabled)
                }
                Text("Kategorie", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (tx.suggested) {
                    Text("Vorschlag: Speichern bestätigt die Kategorie für diesen Händler.", style = MaterialTheme.typography.bodySmall)
                }
                CategoryChips(categories, categoryId, { categoryId = it }, enabled = editsEnabled, allowNone = true)
                NoteField(note, { note = it }, Modifier.focusRequester(noteFocus), enabled = editsEnabled)
                DialogStatus(error)
                OutlinedButton(
                    onClick = { confirmDelete = true },
                    enabled = editsEnabled,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(KontorIcons.Delete, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Umsatz löschen")
                }
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit, enabled = editsEnabled) },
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
                    DialogStatus(null)
                }
            },
            confirmButton = {
                ConfirmButton("Löschen", destructive = true, enabled = editsEnabled, onClick = {
                    scope.launch {
                        writeError("Löschen fehlgeschlagen. Server erreichbar?") { onDelete() }?.let { message ->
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

/** Single-select Kategorie chips; [allowNone] adds "Ohne Kategorie" (null). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CategoryChips(
    categories: List<CategoryDto>,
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
    account: AccountDto,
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
    // A field's problem is shown on that field; [error] is only what the server said.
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
        scope.launch { error = writeError(SAVE_FAILED) { onSave(request) } }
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
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit, enabled = LocalEditsEnabled.current) },
        dismissButton = { CancelButton(onDismiss) },
    )
}
