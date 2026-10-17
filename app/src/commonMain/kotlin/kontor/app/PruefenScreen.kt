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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kontor.shared.AccountDto
import kontor.shared.DataState
import kontor.shared.CategoryDto
import kontor.shared.Destination
import kontor.shared.Direction
import kontor.shared.ResolveEmailRequest
import kontor.shared.ResolveTransactionRequest
import kontor.shared.ReviewEmailDto
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kontor.shared.formatEuro
import kontor.shared.formatGermanDate
import kontor.shared.parseEuroCents
import kontor.shared.parseGermanOrIsoDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.builtins.ListSerializer

/**
 * Prüfen: everything waiting for the owner's decision. Two sections: the emails Kontor could not read, and the Umsätze
 * whose Kategorie is still an unconfirmed Vorschlag. The navigation badge counts only the emails (see the README).
 *
 * Everything is read through the offline read cache (see [DataLayer]); handling an email or confirming a Vorschlag is
 * disabled while the server is unreachable. [DataLayer.refreshAll] after a write also refreshes the badge in the shell.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun PruefenScreen(api: KontorApi) {
    val scope = rememberCoroutineScope()
    val layer = LocalDataLayer.current
    val editsEnabled = LocalEditsEnabled.current
    val suggestionsResource = rememberResource("api/suggestions", ListSerializer(TransactionDto.serializer()))
    val statusResource = rememberResource("api/status", StatusDto.serializer())
    val suggestionsState = suggestionsResource.state
    val vorschlaege = suggestionsState.valueOrNull.orEmpty()
    val suggestionStatus = statusResource.state.valueOrNull
    val categories = rememberResource("api/categories", ListSerializer(CategoryDto.serializer())).state.valueOrNull.orEmpty()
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
            actionError = try {
                layer.call { api.confirmSuggestion(tx.id, categoryId) }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                "Das hat nicht geklappt. Server erreichbar?"
            }
            layer.refreshAll()
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { LargeFlexibleTopAppBar(title = { Text(Destination.PRUEFEN.label) }, scrollBehavior = scrollBehavior) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Both sections stale together while offline; one marker is enough.
            item { OfflineMarker(if (emailsState is DataState.Stale) emailsState else suggestionsState) }
            item {
                Text(
                    "Nicht lesbare E-Mails" + if (emails.isEmpty()) "" else " (${emails.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (emailsState is DataState.Unavailable) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Server nicht erreichbar.", color = MaterialTheme.colorScheme.error)
                        Button(onClick = { scope.launch { emailsResource.refresh() } }) { Text("Erneut versuchen") }
                    }
                }
            } else if (emails.isEmpty() && emailsState !is DataState.Loading) {
                item { Text("Keine nicht lesbaren E-Mails.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            actionError?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            items(emails, key = { "email-${it.id}" }) { email ->
                ReviewEmailCard(email, editsEnabled = editsEnabled, onResolve = { resolving = email }, onDismiss = { dismissing = email })
            }
            item {
                Text(
                    "Vorschläge" + if (vorschlaege.isEmpty()) "" else " (${vorschlaege.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            suggestionStatus?.let { status ->
                if (status.suggestionsPending > 0) {
                    item {
                        Text(
                            "Noch ${status.suggestionsPending} ${if (status.suggestionsPending == 1) "Händler wird" else "Händler werden"} kategorisiert.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                status.suggestionsError?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
            }
            if (suggestionsState is DataState.Loaded && vorschlaege.isEmpty()) {
                item { Text("Keine offenen Vorschläge.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(vorschlaege, key = { "tx-${it.id}" }) { tx ->
                VorschlagCard(
                    tx = tx,
                    categoryName = categories.firstOrNull { it.id == tx.categoryId }?.name ?: "Ohne Kategorie",
                    editsEnabled = editsEnabled,
                    onConfirm = { tx.categoryId?.let { confirm(tx, it) } },
                    onChange = { changing = tx },
                )
            }
        }
    }

    changing?.let { tx ->
        AlertDialog(
            onDismissRequest = { changing = null },
            title = { Text("Kategorie für ${tx.merchant}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Gilt für alle Umsätze dieses Händlers.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        categories.forEach { category ->
                            FilterChip(
                                selected = category.id == tx.categoryId,
                                onClick = { changing = null; confirm(tx, category.id) },
                                enabled = editsEnabled,
                                label = { Text(category.name) },
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { changing = null }) { Text("Abbrechen") } },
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
        AlertDialog(
            onDismissRequest = { dismissing = null },
            title = { Text("Kein Umsatz?") },
            text = { Text("Die E-Mail wird nicht mehr angezeigt und nie wieder importiert.") },
            confirmButton = {
                TextButton(onClick = {
                    dismissing = null
                    scope.launch {
                        actionError = try {
                            layer.call { api.dismissEmail(email.id) }
                            null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            "Das hat nicht geklappt. Server erreichbar?"
                        }
                        layer.refreshAll()
                    }
                }, enabled = editsEnabled) { Text("Kein Umsatz") }
            },
            dismissButton = { TextButton(onClick = { dismissing = null }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun ReviewEmailCard(email: ReviewEmailDto, editsEnabled: Boolean, onResolve: () -> Unit, onDismiss: () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(email.subject ?: "(ohne Betreff)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Eingegangen am ${formatGermanDate(email.receivedAt.toLocalDateTime(TimeZone.currentSystemDefault()).date)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(email.text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onResolve, enabled = editsEnabled) { Text("Umsätze erfassen") }
                OutlinedButton(onClick = onDismiss, enabled = editsEnabled) { Text("Kein Umsatz") }
            }
        }
    }
}

/** One Umsatz whose Kategorie is only a Vorschlag: "Bestätigen" keeps it, "Ändern" picks another. */
@Composable
private fun VorschlagCard(tx: TransactionDto, categoryName: String, editsEnabled: Boolean, onConfirm: () -> Unit, onChange: () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(tx.merchant, style = MaterialTheme.typography.titleMedium)
                Text(formatEuro(tx.amountCents), style = MaterialTheme.typography.titleMedium)
            }
            Text(
                formatGermanDate(tx.date),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("Vorschlag: $categoryName")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onConfirm, enabled = editsEnabled) { Text("Bestätigen") }
                OutlinedButton(onClick = onChange, enabled = editsEnabled) { Text("Ändern") }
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
}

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
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    fun submit() {
        val lines = drafts.map { draft ->
            val date = parseGermanOrIsoDate(draft.date)
            val cents = parseEuroCents(draft.amount)
            when {
                draft.merchant.isBlank() -> { error = "Händler fehlt."; return }
                cents == null || cents == 0L -> { error = "Betrag bitte als Zahl eingeben, z. B. 12,50."; return }
                date == null -> { error = "Datum bitte als TT.MM.JJJJ eingeben."; return }
            }
            ResolveTransactionRequest(date!!, cents!!, draft.direction, draft.merchant.trim())
        }
        error = null
        saving = true
        scope.launch {
            try {
                onSave(ResolveEmailRequest(accountId, lines))
            } catch (e: Exception) {
                error = "Speichern fehlgeschlagen. Server erreichbar?"
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Umsätze erfassen") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Konto")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    accounts.forEach { account ->
                        FilterChip(selected = accountId == account.id, onClick = { accountId = account.id }, label = { Text(account.name) })
                    }
                }
                drafts.forEachIndexed { index, draft ->
                    Text("Umsatz ${index + 1}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = draft.direction == Direction.OUT, onClick = { draft.direction = Direction.OUT }, label = { Text("Ausgabe") })
                        FilterChip(selected = draft.direction == Direction.IN, onClick = { draft.direction = Direction.IN }, label = { Text("Einnahme") })
                    }
                    OutlinedTextField(draft.merchant, { draft.merchant = it }, label = { Text("Händler") }, singleLine = true)
                    OutlinedTextField(draft.amount, { draft.amount = it }, label = { Text("Betrag (EUR)") }, singleLine = true)
                    OutlinedTextField(draft.date, { draft.date = it }, label = { Text("Datum") }, supportingText = { Text("TT.MM.JJJJ") }, singleLine = true)
                    if (drafts.size > 1) TextButton(onClick = { drafts.removeAt(index) }) { Text("Entfernen") }
                }
                TextButton(onClick = { drafts += UmsatzDraft(receivedOn) }) { Text("Weiteren Umsatz hinzufügen") }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = !saving && LocalEditsEnabled.current) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
