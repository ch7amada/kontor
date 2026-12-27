package kontor.app

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kontor.core.AccountKind
import kontor.core.CreateTransactionRequest
import kontor.core.DateRangeFormCheck
import kontor.core.DateRangeFormField
import kontor.core.Destination
import kontor.core.Direction
import kontor.core.Gap
import kontor.core.Overview
import kontor.core.SpendingPeriod
import kontor.core.UmsatzFormCheck
import kontor.core.UmsatzFormField
import kontor.core.checkDateRangeForm
import kontor.core.checkUmsatzForm
import kontor.core.formatEuro
import kontor.core.formatGermanDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlin.math.abs

/**
 * Übersicht: the current Giro Kontostand, the period's net balance (Einnahmen + Ausgaben, total and per Kategorie,
 * switchable by month or a saved custom date range), the number of emails waiting in Prüfen and every open Lücke.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UebersichtScreen(onOpenPruefen: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val container = LocalKontor.current
    var requestedMonth by remember { mutableStateOf<YearMonth?>(null) }
    val overviewQuery = rememberKontorQuery(requestedMonth) { service.overview(requestedMonth) }
    val reviewCount = rememberKontorQuery { service.reviewCount() }.value
    val overview = overviewQuery.value
    ReportDrawnWhen { overview != null }
    var filling by remember { mutableStateOf<Gap?>(null) }
    var pickingRange by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    KontorScreen(title = Destination.UEBERSICHT.label, snackbarHostState = snackbarHostState) {
        if (overview == null) {
            item(key = "state", contentType = "state") { LoadingBlock() }
        }
        overview?.let { data ->
            item(key = "balance", contentType = "balance") { KontostandCard(data) }
            if (data.openGaps.isNotEmpty()) {
                item(key = "gaps-header", contentType = "header") { SectionHeader("Lücken", data.openGaps.size) }
                items(data.openGaps, key = { "gap-${it.id}" }, contentType = { "gap" }) { gap ->
                    LueckeCard(
                        gap = gap,
                        modifier = Modifier.animateItem(),
                        onAcknowledge = {
                            scope.launch {
                                val failed = runKontorAction("Das hat nicht geklappt.") {
                                    container.service.acknowledgeGap(gap.id)
                                    container.notifyChanged()
                                }
                                if (failed == null) snackbarHostState.showSnackbar("Lücke zur Kenntnis genommen")
                                else snackbarHostState.showSnackbar(failed)
                            }
                        },
                        onFill = { filling = gap },
                    )
                }
            }
            val reviewWaiting = (reviewCount ?: 0) > 0
            if (reviewWaiting) item(key = "review", contentType = "review") { ReviewCountCard(reviewCount!!, onOpenPruefen) }
            data.spending?.let { spending ->
                val shownPeriod = requestedMonth?.let(SpendingPeriod::Month) ?: spending.period
                item(key = "spending", contentType = "spending") {
                    SpendingCard(
                        spending = spending,
                        shownPeriod = shownPeriod,
                        onSelectMonth = { requestedMonth = it },
                        onSwitchToMonthly = {
                            scope.launch {
                                val failed = runKontorAction("Das hat nicht geklappt.") {
                                    container.service.clearOverviewRange()
                                    container.notifyChanged()
                                }
                                if (failed == null) requestedMonth = null
                                else snackbarHostState.showSnackbar(failed)
                            }
                        },
                        onPickCustomRange = { pickingRange = true },
                    )
                }
            }
            if (!reviewWaiting) reviewCount?.let { count -> item(key = "review", contentType = "review") { ReviewCountCard(count, onOpenPruefen) } }
        }
    }

    if (pickingRange) {
        val initialPeriod = requestedMonth?.let(SpendingPeriod::Month) ?: overview?.spending?.period
        if (initialPeriod != null) {
            CustomRangeDialog(
                initialFrom = initialPeriod.from,
                initialTo = initialPeriod.to,
                onDismiss = { pickingRange = false },
                onSave = { from, to ->
                    container.service.saveOverviewRange(from, to)
                    container.notifyChanged()
                    withContext(Dispatchers.Main) {
                        requestedMonth = null
                        pickingRange = false
                    }
                },
            )
        }
    }

    filling?.let { gap ->
        val giroId = gap.accountId
        FillGapDialog(
            gap = gap,
            onDismiss = { filling = null },
            onSave = { date, merchant, note ->
                container.service.createTransaction(
                    CreateTransactionRequest(
                        accountId = giroId,
                        date = date,
                        amountCents = if (gap.missingCents < 0) -gap.missingCents else gap.missingCents,
                        direction = if (gap.missingCents < 0) Direction.OUT else Direction.IN,
                        merchant = merchant,
                        note = note,
                    ),
                )
                container.notifyChanged()
                filling = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun KontostandCard(overview: Overview) {
    val giro = overview.balances.firstOrNull { it.kind == AccountKind.GIRO }
    val colors = MaterialTheme.colorScheme
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer),
    ) {
        Box {
            Box(Modifier.matchParentSize().clearAndSetSemantics { }) {
                ShapeIcon(
                    MaterialShapes.Cookie12Sided.toShape(),
                    colors.primary.copy(alpha = 0.14f),
                    colors.primary,
                    Modifier.align(Alignment.TopEnd).wrapContentSize(Alignment.TopEnd, unbounded = true).offset(x = 120.dp, y = (-120).dp).rotate(18f),
                    size = 240.dp,
                )
            }
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ShapeIcon(MaterialShapes.Cookie6Sided.toShape(), colors.primary, colors.onPrimary, icon = KontorIcons.AccountBalance, size = 40.dp)
                    Text("Kontostand Giro", style = MaterialTheme.typography.titleMediumEmphasized)
                }
                Spacer(Modifier.size(4.dp))
                val balance = giro?.balanceCents
                if (balance != null) {
                    AnimatedContent(targetState = balance, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "balance") {
                        Text(formatEuro(it), style = MaterialTheme.typography.displayLargeEmphasized)
                    }
                    giro.asOf?.let { Text("Stand ${formatGermanDate(it)}", style = MaterialTheme.typography.bodyMedium) }
                } else {
                    Text("Noch kein Kontostand", style = MaterialTheme.typography.headlineSmallEmphasized)
                    Text("Er erscheint mit dem ersten Abruf.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun LueckeCard(gap: Gap, onAcknowledge: () -> Unit, onFill: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.errorContainer, contentColor = colors.onErrorContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ShapeIcon(MaterialShapes.SoftBurst.toShape(), colors.error, colors.onError, icon = KontorIcons.Warning, size = 48.dp)
                Column(Modifier.weight(1f)) {
                    Text(
                        "Es fehlen ${formatEuro(abs(gap.missingCents))} an ${if (gap.missingCents < 0) "Ausgaben" else "Eingängen"}",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                    Text("${formatGermanDate(gap.fromDate)} – ${formatGermanDate(gap.toDate)}", style = MaterialTheme.typography.labelLarge)
                }
            }
            Text("Zwischen diesen Tagen fehlen Umsätze in dieser Höhe.", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onFill,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                ) {
                    Icon(KontorIcons.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Umsatz hinzufügen")
                }
                OutlinedButton(
                    onClick = onAcknowledge,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onErrorContainer),
                    border = BorderStroke(1.dp, colors.onErrorContainer),
                ) { Text("Zur Kenntnis genommen") }
            }
        }
    }
}

@Composable
private fun FillGapDialog(gap: Gap, onDismiss: () -> Unit, onSave: suspend (LocalDate, String, String?) -> Unit) {
    val scope = rememberCoroutineScope()
    var date by remember { mutableStateOf(formatGermanDate(gap.toDate)) }
    var merchant by remember { mutableStateOf("Fehlender Umsatz") }
    var note by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf<UmsatzFormCheck.Invalid?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val fields = when (val check = checkUmsatzForm(date, merchant)) {
            is UmsatzFormCheck.Invalid -> { invalid = check; return }
            is UmsatzFormCheck.Valid -> check.fields
        }
        invalid = null
        error = null
        scope.launch { error = runKontorAction { onSave(fields.date, fields.merchant, note.trim().ifEmpty { null }) } }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.Add, contentDescription = null) },
        title = { DialogTitle("Umsatz zur Lücke") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AmountHeadline(formatEuro(gap.missingCents), "Konto Giro")
                MerchantField(
                    merchant, { merchant = it; invalid = invalid.without(UmsatzFormField.MERCHANT) }, error = invalid.on(UmsatzFormField.MERCHANT),
                )
                DateField(date, { date = it; invalid = invalid.without(UmsatzFormField.DATE) }, error = invalid.on(UmsatzFormField.DATE))
                NoteField(note, { note = it })
                DialogStatus(error)
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit) },
        dismissButton = { CancelButton(onDismiss) },
    )
}

private fun DateRangeFormCheck.Invalid?.on(field: DateRangeFormField): String? =
    this?.problems?.firstOrNull { it.field == field }?.message

private fun DateRangeFormCheck.Invalid?.without(field: DateRangeFormField): DateRangeFormCheck.Invalid? {
    val left = this?.problems.orEmpty().filterNot { it.field == field }
    return if (left.isEmpty()) null else DateRangeFormCheck.Invalid(left)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CustomRangeDialog(
    initialFrom: LocalDate,
    initialTo: LocalDate,
    onDismiss: () -> Unit,
    onSave: suspend (LocalDate, LocalDate) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var from by remember { mutableStateOf(formatGermanDate(initialFrom)) }
    var to by remember { mutableStateOf(formatGermanDate(initialTo)) }
    var invalid by remember { mutableStateOf<DateRangeFormCheck.Invalid?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pickingCalendar by remember { mutableStateOf(false) }

    fun submit() {
        val valid = when (val check = checkDateRangeForm(from, to)) {
            is DateRangeFormCheck.Invalid -> { invalid = check; return }
            is DateRangeFormCheck.Valid -> check
        }
        invalid = null
        error = null
        scope.launch { error = runKontorAction { onSave(valid.from, valid.to) } }
    }

    KontorDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(KontorIcons.CalendarMonth, contentDescription = null) },
        title = { DialogTitle("Zeitraum wählen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DateField(
                    date = from,
                    onDate = {
                        from = it
                        invalid = invalid.without(DateRangeFormField.FROM).without(DateRangeFormField.TO)
                    },
                    label = "Von",
                    error = invalid.on(DateRangeFormField.FROM),
                    imeAction = ImeAction.Next,
                )
                DateField(
                    date = to,
                    onDate = {
                        to = it
                        invalid = invalid.without(DateRangeFormField.TO)
                    },
                    label = "Bis",
                    error = invalid.on(DateRangeFormField.TO),
                    imeAction = ImeAction.Done,
                )
                OutlinedButton(
                    onClick = { pickingCalendar = true },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Icon(KontorIcons.CalendarMonth, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Zeitraum im Kalender wählen")
                }
                DialogStatus(error)
            }
        },
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit) },
        dismissButton = { CancelButton(onDismiss) },
    )

    if (pickingCalendar) {
        DateRangePickerFor(
            from = from,
            to = to,
            onPick = { pickedFrom, pickedTo ->
                from = formatGermanDate(pickedFrom)
                to = formatGermanDate(pickedTo)
                invalid = null
                error = null
            },
            onDismiss = { pickingCalendar = false },
        )
    }
}
