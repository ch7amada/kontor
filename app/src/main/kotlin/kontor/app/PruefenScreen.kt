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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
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
import kontor.core.Account
import kontor.core.Destination
import kontor.core.Direction
import kontor.core.ResolveEmailRequest
import kontor.core.ResolveTransactionRequest
import kontor.core.ReviewEmail
import kontor.core.UmsatzFormCheck
import kontor.core.UmsatzFormField
import kontor.core.checkUmsatzForm
import kontor.core.formatGermanDate
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Prüfen: Transaction Emails Kontor could not read, waiting for the owner to enter their Transactions or dismiss them.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PruefenScreen() {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val container = LocalKontor.current
    val accounts = rememberKontorQuery { service.accounts() }.value.orEmpty()
    val emailsQuery = rememberKontorQuery { service.reviewEmails() }
    val emails = emailsQuery.value.orEmpty()
    var actionError by remember { mutableStateOf<String?>(null) }
    var resolving by remember { mutableStateOf<ReviewEmail?>(null) }
    var dismissing by remember { mutableStateOf<ReviewEmail?>(null) }

    KontorScreen(
        title = Destination.PRUEFEN.label,
        snackbarHostState = snackbarHostState,
    ) {
        actionError?.let { item(key = "error", contentType = "error") { ErrorText(it) } }
        when {
            emailsQuery.loading && emailsQuery.value == null -> item(key = "state", contentType = "state") { LoadingBlock() }
            emails.isEmpty() -> item(key = "state", contentType = "state") {
                StatusBlock(
                    icon = KontorIcons.Check,
                    title = "Alles erledigt",
                    text = "Keine E-Mails warten auf dich.",
                    shape = MaterialShapes.Sunny,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            else -> {
                item(key = "emails-header", contentType = "header") { SectionHeader("Nicht lesbare E-Mails", emails.size) }
                items(emails, key = { "email-${it.id}" }, contentType = { "email" }) { email ->
                    ReviewEmailCard(email, Modifier.animateItem(), onResolve = { resolving = email }, onDismiss = { dismissing = email })
                }
            }
        }
    }

    resolving?.let { email ->
        ResolveDialog(
            email = email,
            accounts = accounts,
            onDismiss = { resolving = null },
            onSave = { request ->
                container.service.resolveEmail(email.id, request)
                container.notifyChanged()
                resolving = null
                actionError = null
            },
        )
    }
    dismissing?.let { email ->
        KontorDialog(
            onDismissRequest = { dismissing = null },
            icon = { Icon(KontorIcons.Delete, contentDescription = null) },
            iconContentColor = MaterialTheme.colorScheme.error,
            title = { DialogTitle("Kein Umsatz?") },
            text = { Text("Die E-Mail wird nicht mehr angezeigt und nie wieder importiert.") },
            confirmButton = {
                ConfirmButton("Kein Umsatz", destructive = true, onClick = {
                    dismissing = null
                    scope.launch {
                        actionError = runKontorAction("Das hat nicht geklappt.") {
                            container.service.dismissEmail(email.id)
                            container.notifyChanged()
                        }
                    }
                })
            },
            dismissButton = { CancelButton { dismissing = null } },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ReviewEmailCard(email: ReviewEmail, modifier: Modifier = Modifier, onResolve: () -> Unit, onDismiss: () -> Unit) {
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
                Button(onClick = onResolve, shapes = ButtonDefaults.shapes()) {
                    Icon(KontorIcons.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Umsätze erfassen")
                }
                OutlinedButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text("Kein Umsatz") }
            }
        }
    }
}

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
    email: ReviewEmail,
    accounts: List<Account>,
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
            error = runKontorAction { onSave(ResolveEmailRequest(accountId, lines)) }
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
        confirmButton = { ConfirmButton("Speichern", onClick = ::submit, enabled = !saving) },
        dismissButton = { CancelButton(onDismiss) },
    )
}
