package kontor.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kontor.shared.DATE_HINT
import kontor.shared.UmsatzFormCheck
import kontor.shared.UmsatzFormField
import kontor.shared.formatGermanDate
import kontor.shared.parseGermanOrIsoDate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/*
 * What every dialog and form shares: a centered title, a filled confirm next to a text cancel, and text fields with
 * the fitting keyboard that show their own validation error. A dialog-level ErrorText is left for server errors.
 */

/** A dialog title. Every dialog has an icon above it, so a title that wraps stays centered under it. */
@Composable
fun DialogTitle(text: String, maxLines: Int = Int.MAX_VALUE) {
    Text(text, textAlign = TextAlign.Center, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/** The primary action of a dialog, filled; [destructive] (deleting for good) gives it the error color. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ConfirmButton(text: String, onClick: () -> Unit, enabled: Boolean = true, destructive: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        enabled = enabled,
        shapes = ButtonDefaults.shapes(),
        colors = if (destructive) ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError) else ButtonDefaults.buttonColors(),
    ) {
        Text(text)
    }
}

/** "Abbrechen" beside a [ConfirmButton]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CancelButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, shapes = ButtonDefaults.shapes()) { Text("Abbrechen") }
}

/** This check's problem with [field], if any: that field's error. */
fun UmsatzFormCheck.Invalid?.on(field: UmsatzFormField): String? = this?.problems?.firstOrNull { it.field == field }?.message

/**
 * This check without the problem of the [field] the owner just edited (the two Original Amount fields count as one),
 * or null once no problem is left.
 */
fun UmsatzFormCheck.Invalid?.without(field: UmsatzFormField): UmsatzFormCheck.Invalid? {
    val original = setOf(UmsatzFormField.ORIGINAL_AMOUNT, UmsatzFormField.ORIGINAL_CURRENCY)
    val left = this?.problems.orEmpty().filterNot { it.field == field || (it.field in original && field in original) }
    return if (left.isEmpty()) null else UmsatzFormCheck.Invalid(left)
}

/**
 * An outlined text field that shows its own validation [error] (error outline, the message below it) in place of the
 * [hint]. [isError] alone marks the field when its message is shown elsewhere. The text is bodyLarge, the M3 input
 * size, not the smaller text style a dialog provides around it.
 */
@Composable
fun FormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    error: String? = null,
    isError: Boolean = error != null,
    hint: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = true,
    trailingIcon: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
) {
    OutlinedTextField(
        value,
        onValueChange,
        modifier.fillMaxWidth(),
        enabled = enabled,
        textStyle = textStyle,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingIcon = trailingIcon,
        suffix = suffix,
        supportingText = (error ?: hint)?.let { { Text(it) } },
        isError = isError,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
    )
}

/** The Betrag field: German notation on the decimal keyboard, with the euro sign as suffix. */
@Composable
internal fun AmountField(amount: String, onAmount: (String) -> Unit, enabled: Boolean = true, error: String? = null) {
    FormField(
        amount, onAmount, "Betrag", enabled = enabled, error = error,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
        suffix = { Text("€") }, textStyle = MaterialTheme.typography.titleLarge,
    )
}

/** The Händler field: a name, so every word starts upper-case. */
@Composable
internal fun MerchantField(merchant: String, onMerchant: (String) -> Unit, enabled: Boolean = true, error: String? = null) {
    FormField(
        merchant, onMerchant, "Händler", enabled = enabled, error = error,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
    )
}

/** The Notiz field: free text in sentences. It is the last field of its dialog, hence "Done". */
@Composable
internal fun NoteField(note: String, onNote: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    FormField(
        note, onNote, "Notiz", modifier, enabled = enabled, singleLine = false,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    )
}

/**
 * A date as German text (TT.MM.JJJJ), typed or picked: the calendar icon opens the Material date picker, which writes
 * the picked day back in the same format. [onNext] moves the focus on the keyboard's "Next" when the following field
 * is not the next focusable one.
 */
@Composable
internal fun DateField(
    date: String,
    onDate: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Datum",
    enabled: Boolean = true,
    error: String? = null,
    imeAction: ImeAction = ImeAction.Next,
    onNext: (() -> Unit)? = null,
) {
    var picking by remember { mutableStateOf(false) }
    FormField(
        date, onDate, label, modifier, enabled = enabled, error = error, hint = DATE_HINT,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = imeAction),
        keyboardActions = KeyboardActions(onNext = onNext?.let { next -> { next() } }),
        trailingIcon = {
            // Not a focus stop: "Next" on the keyboard goes on to the following field, not to this icon.
            IconButton(onClick = { picking = true }, enabled = enabled, modifier = Modifier.focusProperties { canFocus = false }) {
                Icon(KontorIcons.CalendarMonth, contentDescription = "Datum im Kalender wählen")
            }
        },
    )
    if (picking) DatePickerFor(date, onPick = onDate, onDismiss = { picking = false })
}

/** The date picker of a [DateField], opened on the typed day (if it is one); headline and title in German. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatePickerFor(date: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = remember { parseGermanOrIsoDate(date)?.toPickerMillis() })
    val picked = state.selectedDateMillis?.let(::pickerDate)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            ConfirmButton("Übernehmen", onClick = { picked?.let { onPick(formatGermanDate(it)) }; onDismiss() }, enabled = picked != null)
        },
        dismissButton = { CancelButton(onDismiss) },
    ) {
        DatePicker(
            state,
            title = { Text("Datum wählen", Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp)) },
            headline = { Text(picked?.let(::formatGermanDate) ?: DATE_HINT, Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp)) },
            // Typing is what the text field is for.
            showModeToggle = false,
        )
    }
}

/** The date picker works in UTC midnights. */
private fun LocalDate.toPickerMillis(): Long = atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

private fun pickerDate(millis: Long): LocalDate = Instant.fromEpochMilliseconds(millis).toLocalDateTime(TimeZone.UTC).date

private const val AMOUNT_LABEL = "Originalbetrag"
private val CURRENCY_FIELD_WIDTH = 104.dp

/**
 * The optional Original Amount of a manual Umsatz: amount and ISO currency code, for reference only (never in totals).
 * The currency field has a fixed width that fits its label; a problem with the pair ([invalid]) marks the field it is
 * about and is spelled out below both, as it is too long for the narrow currency field. Where the row leaves the amount
 * field too little room for its label (a card inside a dialog, a large font), the currency field goes below it.
 */
@Composable
internal fun OriginalAmountFields(
    amount: String,
    onAmount: (String) -> Unit,
    currency: String,
    onCurrency: (String) -> Unit,
    enabled: Boolean = true,
    invalid: UmsatzFormCheck.Invalid? = null,
    currencyImeAction: ImeAction = ImeAction.Next,
    onCurrencyNext: (() -> Unit)? = null,
) {
    val amountError = invalid.on(UmsatzFormField.ORIGINAL_AMOUNT)
    val currencyError = invalid.on(UmsatzFormField.ORIGINAL_CURRENCY)
    val amountField: @Composable (Modifier) -> Unit = { modifier ->
        FormField(
            amount, onAmount, AMOUNT_LABEL, modifier, enabled = enabled, isError = amountError != null,
            hint = "bei Fremdwährung",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
        )
    }
    val currencyField: @Composable (Modifier) -> Unit = { modifier ->
        FormField(
            currency, { onCurrency(it.uppercase().take(3)) }, "Währung", modifier, enabled = enabled,
            isError = currencyError != null, hint = "z. B. USD",
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = currencyImeAction),
            keyboardActions = KeyboardActions(onNext = onCurrencyNext?.let { next -> { next() } }),
        )
    }
    // The label sits 16dp in from each side of an outlined field.
    val labelRoom = textWidth(AMOUNT_LABEL, MaterialTheme.typography.bodyLarge) + 32.dp
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints {
            if (maxWidth - CURRENCY_FIELD_WIDTH - 8.dp >= labelRoom) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    amountField(Modifier.weight(1f))
                    currencyField(Modifier.width(CURRENCY_FIELD_WIDTH))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    amountField(Modifier.fillMaxWidth())
                    currencyField(Modifier.fillMaxWidth())
                }
            }
        }
        (amountError ?: currencyError)?.let {
            Text(
                it,
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
