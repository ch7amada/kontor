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
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberDateRangePickerState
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kontor.core.DATE_HINT
import kontor.core.UmsatzFormCheck
import kontor.core.UmsatzFormField
import kontor.core.formatGermanDate
import kontor.core.parseGermanOrIsoDate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@Composable
fun DialogTitle(text: String, maxLines: Int = Int.MAX_VALUE) {
    Text(text, textAlign = TextAlign.Center, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CancelButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, shapes = ButtonDefaults.shapes()) { Text("Abbrechen") }
}

fun UmsatzFormCheck.Invalid?.on(field: UmsatzFormField): String? = this?.problems?.firstOrNull { it.field == field }?.message

fun UmsatzFormCheck.Invalid?.without(field: UmsatzFormField): UmsatzFormCheck.Invalid? {
    val original = setOf(UmsatzFormField.ORIGINAL_AMOUNT, UmsatzFormField.ORIGINAL_CURRENCY)
    val left = this?.problems.orEmpty().filterNot { it.field == field || (it.field in original && field in original) }
    return if (left.isEmpty()) null else UmsatzFormCheck.Invalid(left)
}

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
    visualTransformation: VisualTransformation = VisualTransformation.None,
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
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
    )
}

@Composable
internal fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    hint: String? = null,
    imeAction: ImeAction = ImeAction.Done,
) {
    var visible by remember { mutableStateOf(false) }
    FormField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        modifier = modifier,
        error = error,
        hint = hint,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = imeAction),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }, modifier = Modifier.focusProperties { canFocus = false }) {
                Icon(
                    if (visible) KontorIcons.VisibilityOff else KontorIcons.Visibility,
                    contentDescription = if (visible) "Passwort verbergen" else "Passwort anzeigen",
                )
            }
        },
    )
}

@Composable
internal fun AmountField(amount: String, onAmount: (String) -> Unit, enabled: Boolean = true, error: String? = null) {
    FormField(
        amount, onAmount, "Betrag", enabled = enabled, error = error,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
        suffix = { Text("€") }, textStyle = MaterialTheme.typography.titleLarge,
    )
}

@Composable
internal fun MerchantField(merchant: String, onMerchant: (String) -> Unit, enabled: Boolean = true, error: String? = null) {
    FormField(
        merchant, onMerchant, "Händler", enabled = enabled, error = error,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
    )
}

@Composable
internal fun NoteField(note: String, onNote: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    FormField(
        note, onNote, "Notiz", modifier, enabled = enabled, singleLine = false,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    )
}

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
            IconButton(onClick = { picking = true }, enabled = enabled, modifier = Modifier.focusProperties { canFocus = false }) {
                Icon(KontorIcons.CalendarMonth, contentDescription = "Datum im Kalender wählen")
            }
        },
    )
    if (picking) DatePickerFor(date, onPick = onDate, onDismiss = { picking = false })
}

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
            showModeToggle = false,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateRangePickerFor(
    from: String,
    to: String,
    onPick: (LocalDate, LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialFrom = remember { parseGermanOrIsoDate(from) }
    val initialTo = remember { parseGermanOrIsoDate(to) }
    val validOrder = initialFrom != null && initialTo != null && initialFrom <= initialTo
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initialFrom?.toPickerMillis(),
        initialSelectedEndDateMillis = if (validOrder) initialTo.toPickerMillis() else null,
    )
    val start = state.selectedStartDateMillis?.let(::pickerDate)
    val end = state.selectedEndDateMillis?.let(::pickerDate)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            ConfirmButton(
                "Übernehmen",
                onClick = {
                    if (start != null && end != null) onPick(start, end)
                    onDismiss()
                },
                enabled = start != null && end != null,
            )
        },
        dismissButton = { CancelButton(onDismiss) },
    ) {
        DateRangePicker(
            state = state,
            modifier = Modifier.weight(1f, fill = false),
            title = { Text("Zeitraum wählen", Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp)) },
            headline = {
                val label = when {
                    start != null && end != null -> "${formatGermanDate(start)} – ${formatGermanDate(end)}"
                    start != null -> "${formatGermanDate(start)} – $DATE_HINT"
                    else -> "$DATE_HINT – $DATE_HINT"
                }
                Text(label, Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp))
            },
            showModeToggle = false,
        )
    }
}

private fun LocalDate.toPickerMillis(): Long = atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

private fun pickerDate(millis: Long): LocalDate = Instant.fromEpochMilliseconds(millis).toLocalDateTime(TimeZone.UTC).date

private const val AMOUNT_LABEL = "Originalbetrag"
private val CURRENCY_FIELD_WIDTH = 104.dp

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
