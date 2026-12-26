package kontor.app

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
import androidx.compose.ui.unit.dp
import kontor.shared.AccountKind
import kontor.shared.CreateTransactionRequest
import kontor.shared.DataState
import kontor.shared.Destination
import kontor.shared.Direction
import kontor.shared.GapDto
import kontor.shared.OverviewDto
import kontor.shared.StatusDto
import kontor.shared.UmsatzFormCheck
import kontor.shared.UmsatzFormField
import kontor.shared.checkUmsatzForm
import kontor.shared.formatEuro
import kontor.shared.formatGermanDate
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlin.math.abs

/**
 * Übersicht: the current Giro Kontostand, the month's net balance (Einnahmen + Ausgaben, total and per Kategorie,
 * switchable by month), the number of emails waiting in Prüfen and every open Lücke.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UebersichtScreen(api: KontorApi, onChangeServer: (() -> Unit)?, onOpenPruefen: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val layer = LocalDataLayer.current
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
    val snackbarHostState = remember { SnackbarHostState() }

    KontorScreen(title = Destination.UEBERSICHT.label, offline = overviewState, snackbarHostState = snackbarHostState) {
        if (overview == null) {
            item(key = "state") {
                if (overviewState is DataState.Unavailable) {
                    UnavailableBlock(onRetry = { scope.launch { overviewResource.refresh() } }, onChangeServer = onChangeServer)
                } else {
                    LoadingBlock()
                }
            }
        }
        overview?.let { data ->
            item(key = "balance") { KontostandCard(data) }
            // Lücken need action, so they come right after the Kontostand they concern.
            if (data.openGaps.isNotEmpty()) {
                item(key = "gaps-header") { SectionHeader("Lücken", data.openGaps.size) }
                items(data.openGaps, key = { "gap-${it.id}" }) { gap ->
                    LueckeCard(
                        gap = gap,
                        modifier = Modifier.animateItem(),
                        onAcknowledge = {
                            scope.launch {
                                // The reload below shows whether it worked.
                                val failed = writeError("Das hat nicht geklappt. Server erreichbar?") { layer.call { api.acknowledgeGap(gap.id) } }
                                layer.refreshAll()
                                if (failed == null) snackbarHostState.showSnackbar("Lücke zur Kenntnis genommen")
                            }
                        },
                        onFill = { filling = gap },
                    )
                }
            }
            // Emails waiting in Prüfen are action items too; with nothing waiting the card moves below the spending.
            val reviewWaiting = (reviewCount ?: 0) > 0
            if (reviewWaiting) item(key = "review") { ReviewCountCard(reviewCount!!, onOpenPruefen) }
            data.spending?.let { spending ->
                item(key = "spending") { SpendingCard(spending, requestedMonth ?: spending.month) { requestedMonth = it } }
            }
            if (!reviewWaiting) reviewCount?.let { count -> item(key = "review") { ReviewCountCard(count, onOpenPruefen) } }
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

/** The hero of Übersicht: the Giro Kontostand, large, on the primary container with a decorative shape behind it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun KontostandCard(overview: OverviewDto) {
    val giro = overview.balances.firstOrNull { it.kind == AccountKind.GIRO }
    val colors = MaterialTheme.colorScheme
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer),
    ) {
        Box {
            // Decoration only: a big, slightly turned cookie centered on the top-right corner, so a quarter of it shows.
            // It fills the card's size without adding to it, so the card is only as tall as its text.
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
private fun LueckeCard(gap: GapDto, onAcknowledge: () -> Unit, onFill: () -> Unit, modifier: Modifier = Modifier) {
    val enabled = LocalEditsEnabled.current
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
                    // The sign says which way the money is missing (as FillGapDialog books it); the amount reads as a magnitude.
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
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                ) {
                    Icon(KontorIcons.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Umsatz hinzufügen")
                }
                // On the error container, label and outline take its content color (the default outline is too faint).
                OutlinedButton(
                    onClick = onAcknowledge,
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onErrorContainer),
                    border = BorderStroke(1.dp, colors.onErrorContainer),
                ) { Text("Zur Kenntnis genommen") }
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
    // A field's problem is shown on that field; [error] is only what the server said.
    var invalid by remember { mutableStateOf<UmsatzFormCheck.Invalid?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val fields = when (val check = checkUmsatzForm(date, merchant)) {
            is UmsatzFormCheck.Invalid -> { invalid = check; return }
            is UmsatzFormCheck.Valid -> check.fields
        }
        invalid = null
        error = null
        scope.launch { error = writeError(SAVE_FAILED) { onSave(fields.date, fields.merchant, note.trim().ifEmpty { null }) } }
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
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit, enabled = LocalEditsEnabled.current) },
        dismissButton = { CancelButton(onDismiss) },
    )
}
