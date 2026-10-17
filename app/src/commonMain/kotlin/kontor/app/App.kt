package kontor.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kontor.shared.AccountDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.TransactionDto
import kontor.shared.formatEuro
import kontor.shared.parseEuroCents
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock

/**
 * @param serverUrl the Kontor server, or null if it still has to be asked for (Android, first launch).
 *   The web app passes its own origin.
 * @param onServerUrlChosen called with the entered URL so the host can remember it; null where the
 *   server URL is fixed (web), which also hides the option to change it.
 */
@Composable
fun App(serverUrl: String?, onServerUrlChosen: ((String) -> Unit)? = null) {
    MaterialTheme {
        if (serverUrl == null) {
            ServerUrlScreen(onServerUrlChosen ?: {})
        } else {
            val api = remember(serverUrl) { KontorApi(serverUrl) }
            UmsaetzeScreen(api, onChangeServer = onServerUrlChosen?.let { choose -> { choose("") } })
        }
    }
}

@Composable
private fun ServerUrlScreen(onChosen: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Kontor", style = MaterialTheme.typography.headlineMedium)
        Text("Adresse des Kontor-Servers, z. B. http://100.64.0.1:8080")
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Server-Adresse") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { onChosen(normalizeServerUrl(url)) }, enabled = url.isNotBlank()) { Text("Weiter") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UmsaetzeScreen(api: KontorApi, onChangeServer: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf<List<AccountDto>>(emptyList()) }
    var transactions by remember { mutableStateOf<List<TransactionDto>>(emptyList()) }
    var loadError by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }

    suspend fun load() {
        try {
            accounts = api.accounts()
            transactions = api.transactions()
            loadError = false
        } catch (e: Exception) {
            loadError = true
        }
    }
    LaunchedEffect(api) { load() }

    val bargeld = accounts.firstOrNull { it.name == "Bargeld" }
    Scaffold(
        topBar = { TopAppBar(title = { Text("Umsätze") }) },
        floatingActionButton = {
            if (bargeld != null) FloatingActionButton(onClick = { adding = true }) { Text("+") }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (loadError) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Server nicht erreichbar.", color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { scope.launch { load() } }) { Text("Erneut versuchen") }
                        if (onChangeServer != null) TextButton(onClick = onChangeServer) { Text("Server-Adresse ändern") }
                    }
                }
            } else if (transactions.isEmpty()) {
                Text("Noch keine Umsätze.", Modifier.padding(16.dp))
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(transactions, key = { it.id }) { tx ->
                    ListItem(
                        headlineContent = { Text(tx.merchant) },
                        supportingContent = {
                            Text(listOfNotNull(tx.date.toString(), accounts.firstOrNull { it.id == tx.accountId }?.name, tx.note).joinToString(" · "))
                        },
                        trailingContent = {
                            Text(
                                formatEuro(tx.amountCents),
                                color = if (tx.direction == Direction.OUT) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                        },
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    if (adding && bargeld != null) {
        NewUmsatzDialog(
            account = bargeld,
            onDismiss = { adding = false },
            onSave = { request ->
                api.createTransaction(request)
                load()
                adding = false
            },
        )
    }
}

@Composable
private fun NewUmsatzDialog(account: AccountDto, onDismiss: () -> Unit, onSave: suspend (CreateTransactionRequest) -> Unit) {
    val scope = rememberCoroutineScope()
    var date by remember { mutableStateOf(Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()) }
    var amount by remember { mutableStateOf("") }
    var direction by remember { mutableStateOf(Direction.OUT) }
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
            } catch (e: Exception) {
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
        confirmButton = { TextButton(onClick = ::submit) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
