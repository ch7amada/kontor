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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import kontor.shared.AccountKind
import kontor.shared.CreateTransactionRequest
import kontor.shared.Destination
import kontor.shared.Direction
import kontor.shared.GapDto
import kontor.shared.DataState
import kontor.shared.OverviewDto
import kontor.shared.StatusDto
import kontor.shared.DATE_HINT
import kontor.shared.UmsatzFormCheck
import kontor.shared.checkUmsatzForm
import kontor.shared.formatEuro
import kontor.shared.formatGermanDate
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth

/**
 * Übersicht: the current Giro Kontostand, the month's spending (total and per Kategorie, switchable by month),
 * the number of emails waiting in Prüfen and every open Lücke.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UebersichtScreen(api: KontorApi, onChangeServer: (() -> Unit)?, onOpenPruefen: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val layer = LocalDataLayer.current
    val editsEnabled = LocalEditsEnabled.current
    /** The month the owner switched to; null until then, meaning the server's current month. */
    var requestedMonth by remember { mutableStateOf<YearMonth?>(null) }
    val overviewResource = rememberResource(
        "api/overview", OverviewDto.serializer(), requestedMonth?.let { mapOf("month" to it.toString()) } ?: emptyMap(),
    )
    val overviewState = overviewResource.state
    // The count is a nicety: if only this read fails, the rest of Übersicht still shows.
    val reviewCount = rememberResource("api/status", StatusDto.serializer()).state.valueOrNull?.mailbox?.reviewCount
    // Keep the last data on screen while the next month loads instead of flashing empty.
    var overview by remember { mutableStateOf<OverviewDto?>(null) }
    overviewState.valueOrNull?.let { overview = it }
    var filling by remember { mutableStateOf<GapDto?>(null) }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { LargeFlexibleTopAppBar(title = { Text(Destination.UEBERSICHT.label) }, scrollBehavior = scrollBehavior) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (overviewState is DataState.Stale) item { OfflineMarker(overviewState) }
            if (overviewState is DataState.Unavailable && overview == null) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Server nicht erreichbar.", color = MaterialTheme.colorScheme.error)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { scope.launch { overviewResource.refresh() } }) { Text("Erneut versuchen") }
                            if (onChangeServer != null) TextButton(onClick = onChangeServer) { Text("Server-Adresse ändern") }
                        }
                    }
                }
            }
            overview?.let { data ->
                item { KontostandCard(data) }
                data.spending?.let { spending ->
                    // Steps from the month last asked for, so quick taps don't repeat while the server answers.
                    item { MonthSwitcher(spending.copy(month = requestedMonth ?: spending.month)) { requestedMonth = it } }
                    item { SpendingTotalCard(spending) }
                    item { SpendingChartCard(spending) }
                }
                reviewCount?.let { count -> item { ReviewCountCard(count, onOpenPruefen) } }
                if (data.openGaps.isNotEmpty()) {
                    item {
                        Text("Lücken", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                    }
                    items(data.openGaps, key = { it.id }) { gap ->
                        LueckeCard(
                            gap = gap,
                            enabled = editsEnabled,
                            onAcknowledge = {
                                scope.launch {
                                    // The reload below shows whether it worked.
                                    writeError("Das hat nicht geklappt. Server erreichbar?") { layer.call { api.acknowledgeGap(gap.id) } }
                                    layer.refreshAll()
                                }
                            },
                            onFill = { filling = gap },
                        )
                    }
                }
            }
        }
    }

    filling?.let { gap ->
        val giroId = gap.accountId
        FillGapDialog(
            gap = gap,
            onDismiss = { filling = null },
            onSave = { date, merchant, note ->
                layer.call { api.createTransaction(
                    CreateTransactionRequest(
                        accountId = giroId,
                        date = date,
                        amountCents = if (gap.missingCents < 0) -gap.missingCents else gap.missingCents,
                        direction = if (gap.missingCents < 0) Direction.OUT else Direction.IN,
                        merchant = merchant,
                        note = note,
                    ),
                ) }
                layer.refreshAll()
                filling = null
            },
        )
    }
}

@Composable
private fun KontostandCard(overview: OverviewDto) {
    val giro = overview.balances.firstOrNull { it.kind == AccountKind.GIRO }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Kontostand Giro", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (giro?.balanceCents != null) {
                Text(formatEuro(giro.balanceCents!!), style = MaterialTheme.typography.displayMedium)
                giro.asOf?.let { Text("Stand ${formatGermanDate(it)}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                Text("Noch kein Kontostand", style = MaterialTheme.typography.headlineSmall)
                Text("Er erscheint mit dem ersten Abruf.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun LueckeCard(gap: GapDto, enabled: Boolean, onAcknowledge: () -> Unit, onFill: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Lücke: ${formatEuro(gap.missingCents)}", style = MaterialTheme.typography.titleLarge)
            Text("Zwischen ${formatGermanDate(gap.fromDate)} und ${formatGermanDate(gap.toDate)} fehlen Umsätze in dieser Höhe.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onFill, enabled = enabled) { Text("Umsatz hinzufügen") }
                OutlinedButton(onClick = onAcknowledge, enabled = enabled) { Text("Zur Kenntnis genommen") }
            }
        }
    }
}

/** A manual Giro Umsatz for exactly the missing amount, which fills the Lücke. */
@Composable
private fun FillGapDialog(gap: GapDto, onDismiss: () -> Unit, onSave: suspend (LocalDate, String, String?) -> Unit) {
    val scope = rememberCoroutineScope()
    var date by remember { mutableStateOf(formatGermanDate(gap.toDate)) }
    var merchant by remember { mutableStateOf("Fehlender Umsatz") }
    var note by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val fields = when (val check = checkUmsatzForm(date, merchant)) {
            is UmsatzFormCheck.Invalid -> { error = check.message; return }
            is UmsatzFormCheck.Valid -> check.fields
        }
        error = null
        scope.launch { error = writeError(SAVE_FAILED) { onSave(fields.date, fields.merchant, note.trim().ifEmpty { null }) } }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Umsatz zur Lücke") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Konto: Giro")
                Text("Betrag: ${formatEuro(gap.missingCents)}", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(merchant, { merchant = it }, label = { Text("Händler") }, singleLine = true)
                OutlinedTextField(date, { date = it }, label = { Text("Datum") }, supportingText = { Text(DATE_HINT) }, singleLine = true)
                OutlinedTextField(note, { note = it }, label = { Text("Notiz (optional)") })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = LocalEditsEnabled.current) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
