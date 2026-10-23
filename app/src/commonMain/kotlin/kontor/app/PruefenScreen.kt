package kontor.app

import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kontor.shared.AccountDto
import kontor.shared.CategoryDto
import kontor.shared.DataState
import kontor.shared.Destination
import kontor.shared.Direction
import kontor.shared.ResolveEmailRequest
import kontor.shared.ResolveTransactionRequest
import kontor.shared.ReviewEmailDto
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kontor.shared.UmsatzFormCheck
import kontor.shared.UmsatzFormField
import kontor.shared.checkUmsatzForm
import kontor.shared.formatGermanDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.builtins.ListSerializer

/**
 * Prüfen: everything waiting for the owner's decision. Two sections: the emails Kontor could not read, and the Umsätze
 * whose Kategorie is still an unconfirmed Vorschlag. The navigation badge counts only the emails (see the README).
 * With nothing waiting it shows one "Alles erledigt" state instead of two empty sections.
 *
 * Everything is read through the offline read cache (see [DataLayer]); handling an email or confirming a Vorschlag is
 * disabled while the server is unreachable. [DataLayer.refreshAll] after a write also refreshes the badge in the shell.
 */
private const val ACTION_FAILED = "Das hat nicht geklappt. Server erreichbar?"

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PruefenScreen(api: KontorApi) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val layer = LocalDataLayer.current
    val editsEnabled = LocalEditsEnabled.current
    val suggestionsResource = rememberResource("api/suggestions", ListSerializer(TransactionDto.serializer()))
    val statusResource = rememberResource("api/status", StatusDto.serializer())
    val suggestionsState = suggestionsResource.state
    val vorschlaege = suggestionsState.valueOrNull.orEmpty()
    val vorschlaegeByMerchant = remember(vorschlaege) { vorschlaege.groupBy { it.merchant }.values.toList() }
    val suggestionStatus = statusResource.state.valueOrNull
    val categories = rememberResource("api/categories", ListSerializer(CategoryDto.serializer())).state.valueOrNull.orEmpty()
    val categoryNames = remember(categories) { categories.associate { it.id to it.name } }
    var changing by remember { mutableStateOf<TransactionDto?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var resolving by remember { mutableStateOf<ReviewEmailDto?>(null) }
    var dismissing by remember { mutableStateOf<ReviewEmailDto?>(null) }

    val accounts = rememberResource("api/accounts", ListSerializer(AccountDto.serializer())).state.valueOrNull.orEmpty()
    val emailsResource = rememberResource("api/review/emails", ListSerializer(ReviewEmailDto.serializer()))
    val emailsState = emailsResource.state
    val emails = emailsState.valueOrNull.orEmpty()
    // While Händler are still waiting for a Vorschlag, look again every few seconds so new ones show up.
    val pendingCount = suggestionStatus?.suggestionsPending ?: 0
    LaunchedEffect(api, pendingCount) {
        while (pendingCount > 0) {
            delay(3000)
            suggestionsResource.refresh()
            statusResource.refresh()
        }
    }

    fun confirm(tx: TransactionDto, categoryId: Long) {
        scope.launch {
            val failed = writeError(ACTION_FAILED) { layer.call { api.confirmSuggestion(tx.id, categoryId) } }
            actionError = failed
            layer.refreshAll()
            if (failed == null) snackbarHostState.showSnackbar("Vorschlag übernommen")
        }
    }

    val loading = emailsState is DataState.Loading && emails.isEmpty() || suggestionsState is DataState.Loading && vorschlaege.isEmpty()
    val suggestionsBusy = pendingCount > 0 || suggestionStatus?.suggestionsError != null
    val allDone = !loading && emailsState !is DataState.Unavailable && emails.isEmpty() && vorschlaege.isEmpty() && !suggestionsBusy

    // Both sections stale together while offline; one marker is enough.
    KontorScreen(
        title = Destination.PRUEFEN.label,
        offline = if (emailsState is DataState.Stale) emailsState else suggestionsState,
        snackbarHostState = snackbarHostState,
    ) {
        actionError?.let { item(key = "error") { ErrorText(it) } }
        when {
            emailsState is DataState.Unavailable && emails.isEmpty() -> item(key = "state") {
                UnavailableBlock(onRetry = { scope.launch { emailsResource.refresh(); suggestionsResource.refresh() } })
            }
            loading -> item(key = "state") { LoadingBlock() }
            allDone -> item(key = "state") {
                StatusBlock(
                    icon = KontorIcons.Check,
                    title = "Alles erledigt",
                    text = "Keine E-Mails und keine Vorschläge warten auf dich.",
                    shape = MaterialShapes.Sunny,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        if (emails.isNotEmpty()) {
            item(key = "emails-header") { SectionHeader("Nicht lesbare E-Mails", emails.size) }
            items(emails, key = { "email-${it.id}" }) { email ->
                ReviewEmailCard(email, Modifier.animateItem(), onResolve = { resolving = email }, onDismiss = { dismissing = email })
            }
        }
        if (vorschlaege.isNotEmpty() || suggestionsBusy) {
            item(key = "suggestions-header") { SectionHeader("Vorschläge", vorschlaegeByMerchant.size) }
        }
        suggestionStatus?.let { status ->
            if (status.suggestionsPending > 0) {
                item(key = "pending") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LoadingIndicator(Modifier.size(32.dp))
                        Text(
                            "Noch ${status.suggestionsPending} ${if (status.suggestionsPending == 1) "Händler wird" else "Händler werden"} kategorisiert.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            status.suggestionsError?.let { error -> item(key = "suggestions-error") { ErrorText(error) } }
        }
        if (vorschlaege.isNotEmpty()) {
            item(key = "suggestions") {
                // One row per Händler: confirming one Vorschlag makes it the Händler-Kategorie, and the server gives the
                // Händler's other waiting Umsätze the same Kategorie (README, Merchant Category).
                SegmentedGroup(vorschlaegeByMerchant, Modifier.animateItem()) { group, shapes ->
                    val first = group.first()
                    SegmentedListItem(
                        onClick = { changing = first },
                        shapes = shapes,
                        colors = groupRowColors(),
                        enabled = editsEnabled,
                        verticalAlignment = Alignment.CenterVertically,
                        leadingContent = { NameAvatar(first.merchant) },
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                val total = group.sumOf { it.amountCents }
                                Text(
                                    if (group.size == 1) "${formatGermanDate(first.date)} · ${signedEuro(total)}"
                                    else "${group.size} Umsätze · ${signedEuro(total)}",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                CategoryTag(first.categoryId?.let { categoryNames[it] }, suggested = true)
                            }
                        },
                        trailingContent = {
                            FilledTonalIconButton(
                                onClick = { first.categoryId?.let { confirm(first, it) } },
                                enabled = editsEnabled && first.categoryId != null,
                                shapes = IconButtonDefaults.shapes(),
                            ) {
                                Icon(KontorIcons.Check, contentDescription = "Vorschlag für ${first.merchant} übernehmen")
                            }
                        },
                    ) {
                        Text(first.merchant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    changing?.let { tx ->
        KontorDialog(
            onDismissRequest = { changing = null },
            icon = { NameAvatar(tx.merchant, size = 56.dp) },
            title = { DialogTitle("Kategorie für ${tx.merchant}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Gilt für alle Umsätze dieses Händlers, auch künftige.")
                    CategoryChips(categories, tx.categoryId, { id -> id?.let { changing = null; confirm(tx, it) } }, enabled = editsEnabled)
                    DialogStatus(null)
                }
            },
            confirmButton = {},
            dismissButton = { CancelButton { changing = null } },
        )
    }
    resolving?.let { email ->
        ResolveDialog(
            email = email,
            accounts = accounts,
            onDismiss = { resolving = null },
            onSave = { request ->
                layer.call { api.resolveEmail(email.id, request) }
                resolving = null
                actionError = null
                layer.refreshAll()
            },
        )
    }
    dismissing?.let { email ->
        KontorDialog(
            onDismissRequest = { dismissing = null },
            icon = { Icon(KontorIcons.Delete, contentDescription = null) },
            // For good: the email never comes back, so this reads as destructive like a delete.
            iconContentColor = MaterialTheme.colorScheme.error,
            title = { DialogTitle("Kein Umsatz?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Die E-Mail wird nicht mehr angezeigt und nie wieder importiert.")
                    DialogStatus(null)
                }
            },
            confirmButton = {
                ConfirmButton("Kein Umsatz", destructive = true, enabled = editsEnabled, onClick = {
                    dismissing = null
                    scope.launch {
                        actionError = writeError(ACTION_FAILED) { layer.call { api.dismissEmail(email.id) } }
                        layer.refreshAll()
                    }
                })
            },
            dismissButton = { CancelButton { dismissing = null } },
        )
    }
}

/** An email Kontor could not read: subject, arrival, the raw text (collapsed to a few lines) and the two decisions. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ReviewEmailCard(email: ReviewEmailDto, modifier: Modifier = Modifier, onResolve: () -> Unit, onDismiss: () -> Unit) {
    val editsEnabled = LocalEditsEnabled.current
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Card(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ShapeIcon(MaterialShapes.Cookie6Sided.toShape(), colors.secondaryContainer, colors.onSecondaryContainer, icon = KontorIcons.Mail, size = 48.dp)
                Column(Modifier.weight(1f)) {
                    Text(email.subject ?: "(ohne Betreff)", style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "Eingegangen am ${formatGermanDate(email.receivedAt.toLocalDateTime(TimeZone.currentSystemDefault()).date)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHighest) {
                Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp).animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
                    Text(
                        email.text,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        maxLines = if (expanded) Int.MAX_VALUE else 8,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.align(Alignment.End)) {
                        Text(if (expanded) "Weniger anzeigen" else "Ganze E-Mail anzeigen")
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onResolve, enabled = editsEnabled, shapes = ButtonDefaults.shapes()) {
                    Icon(KontorIcons.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Umsätze erfassen")
                }
                OutlinedButton(onClick = onDismiss, enabled = editsEnabled, shapes = ButtonDefaults.shapes()) { Text("Kein Umsatz") }
            }
        }
    }
}

/** One Umsatz being typed in; [date] and [amount] stay text until the form is submitted. */
private class UmsatzDraft(date: String) {
    var direction by mutableStateOf(Direction.OUT)
    var amount by mutableStateOf("")
    var merchant by mutableStateOf("")
    var date by mutableStateOf(date)
    var originalAmount by mutableStateOf("")
    var originalCurrency by mutableStateOf("")
    var invalid by mutableStateOf<UmsatzFormCheck.Invalid?>(null)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ResolveDialog(
    email: ReviewEmailDto,
    accounts: List<AccountDto>,
    onDismiss: () -> Unit,
    onSave: suspend (ResolveEmailRequest) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val receivedOn = remember(email) { formatGermanDate(email.receivedAt.toLocalDateTime(TimeZone.currentSystemDefault()).date) }
    var accountId by remember { mutableStateOf(email.accountId) }
    val drafts = remember(email) { mutableStateListOf(UmsatzDraft(receivedOn)) }
    // A field's problem is shown on that field of its draft; [error] is only what the server said.
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    fun submit() {
        // Every draft is checked, so each one shows all of its problems at once.
        val checks = drafts.map { draft ->
            checkUmsatzForm(draft.date, draft.merchant, draft.amount, draft.originalAmount, draft.originalCurrency).also {
                draft.invalid = it as? UmsatzFormCheck.Invalid
            }
        }
        if (checks.any { it is UmsatzFormCheck.Invalid }) return
        val lines = checks.zip(drafts) { check, draft ->
            val fields = (check as UmsatzFormCheck.Valid).fields
            ResolveTransactionRequest(fields.date, fields.amountCents!!, draft.direction, fields.merchant, originalAmount = fields.originalAmount)
        }
        error = null
        saving = true
        scope.launch {
            error = writeError(SAVE_FAILED) { onSave(ResolveEmailRequest(accountId, lines)) }
            if (error != null) saving = false
        }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.Mail, contentDescription = null) },
        title = { DialogTitle("Umsätze erfassen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AccountChoice(accounts, accountId, { accountId = it })
                drafts.forEachIndexed { index, draft ->
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Umsatz ${index + 1}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmallEmphasized)
                                if (drafts.size > 1) {
                                    IconButton(onClick = { drafts.removeAt(index) }) { Icon(KontorIcons.Close, contentDescription = "Umsatz ${index + 1} entfernen") }
                                }
                            }
                            DirectionChoice(draft.direction, { draft.direction = it })
                            AmountField(
                                draft.amount, { draft.amount = it; draft.invalid = draft.invalid.without(UmsatzFormField.AMOUNT) },
                                error = draft.invalid.on(UmsatzFormField.AMOUNT),
                            )
                            MerchantField(
                                draft.merchant, { draft.merchant = it; draft.invalid = draft.invalid.without(UmsatzFormField.MERCHANT) },
                                error = draft.invalid.on(UmsatzFormField.MERCHANT),
                            )
                            DateField(
                                draft.date, { draft.date = it; draft.invalid = draft.invalid.without(UmsatzFormField.DATE) },
                                error = draft.invalid.on(UmsatzFormField.DATE),
                            )
                            // The last field of a draft; the next draft starts with buttons, so the keyboard closes here.
                            OriginalAmountFields(
                                draft.originalAmount, { draft.originalAmount = it; draft.invalid = draft.invalid.without(UmsatzFormField.ORIGINAL_AMOUNT) },
                                draft.originalCurrency, { draft.originalCurrency = it; draft.invalid = draft.invalid.without(UmsatzFormField.ORIGINAL_CURRENCY) },
                                invalid = draft.invalid,
                                currencyImeAction = ImeAction.Done,
                            )
                        }
                    }
                }
                OutlinedButton(onClick = { drafts += UmsatzDraft(receivedOn) }, shapes = ButtonDefaults.shapes()) {
                    Icon(KontorIcons.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Weiteren Umsatz hinzufügen")
                }
                DialogStatus(error)
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit, enabled = !saving && LocalEditsEnabled.current) },
        dismissButton = { CancelButton(onDismiss) },
    )
}
