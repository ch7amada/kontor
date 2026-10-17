package kontor.app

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
import kontor.shared.Destination
import kontor.shared.Direction
import kontor.shared.ResolveEmailRequest
import kontor.shared.ResolveTransactionRequest
import kontor.shared.ReviewEmailDto
import kontor.shared.formatGermanDate
import kontor.shared.parseEuroCents
import kontor.shared.parseGermanOrIsoDate
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Prüfen: everything waiting for the owner's decision. For now one section, the emails Kontor could not read;
 * unconfirmed Vorschläge get their own section here later.
 *
 * @param onChanged called after an email was handled, so the shell can refresh the badge.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PruefenScreen(api: KontorApi, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf<List<AccountDto>>(emptyList()) }
    var emails by remember { mutableStateOf<List<ReviewEmailDto>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var resolving by remember { mutableStateOf<ReviewEmailDto?>(null) }
    var dismissing by remember { mutableStateOf<ReviewEmailDto?>(null) }

    suspend fun load() {
        try {
            accounts = api.accounts()
            emails = api.reviewEmails()
            loadError = false
            loaded = true
        } catch (e: Exception) {
            loadError = true
        }
        onChanged()
    }
    LaunchedEffect(api) { load() }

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
            item {
                Text(
                    "Nicht lesbare E-Mails" + if (emails.isEmpty()) "" else " (${emails.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (loadError) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Server nicht erreichbar.", color = MaterialTheme.colorScheme.error)
                        Button(onClick = { scope.launch { load() } }) { Text("Erneut versuchen") }
                    }
                }
            } else if (loaded && emails.isEmpty()) {
                item { Text("Nichts zu prüfen.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            actionError?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            items(emails, key = { it.id }) { email ->
                ReviewEmailCard(email, onResolve = { resolving = email }, onDismiss = { dismissing = email })
            }
        }
    }

    resolving?.let { email ->
        ResolveDialog(
            email = email,
            accounts = accounts,
            onDismiss = { resolving = null },
            onSave = { request ->
                api.resolveEmail(email.id, request)
                resolving = null
                actionError = null
                // The screen's scope: the dialog's own scope ends with the dialog.
                scope.launch { load() }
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
                            api.dismissEmail(email.id)
                            null
                        } catch (e: Exception) {
                            "Das hat nicht geklappt. Server erreichbar?"
                        }
                        load()
                    }
                }) { Text("Kein Umsatz") }
            },
            dismissButton = { TextButton(onClick = { dismissing = null }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun ReviewEmailCard(email: ReviewEmailDto, onResolve: () -> Unit, onDismiss: () -> Unit) {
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
                Button(onClick = onResolve) { Text("Umsätze erfassen") }
                OutlinedButton(onClick = onDismiss) { Text("Kein Umsatz") }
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
        confirmButton = { TextButton(onClick = ::submit, enabled = !saving) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
