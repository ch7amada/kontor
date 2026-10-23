package kontor.shared

import kotlinx.datetime.LocalDate

/** The hint every date field shows; [parseGermanOrIsoDate] also takes ISO dates. */
const val DATE_HINT = "TT.MM.JJJJ"

/**
 * The checked fields of a manual Umsatz form. [amountCents] is null for a form without an amount field (a Lücke fixes
 * it); [originalAmount] is null when the owner left both Original Amount fields empty.
 */
data class UmsatzFields(val date: LocalDate, val merchant: String, val amountCents: Long?, val originalAmount: OriginalAmountDto? = null)

/** The field of an Umsatz form a problem belongs to, so the dialog can mark it. */
enum class UmsatzFormField { AMOUNT, MERCHANT, DATE, ORIGINAL_AMOUNT, ORIGINAL_CURRENCY }

/** One problem of an Umsatz form: the German [message] to show on the [field] it is about. */
data class UmsatzFormProblem(val field: UmsatzFormField, val message: String)

/** The outcome of [checkUmsatzForm]: the parsed fields, or every problem (at most one per field, in field order). */
sealed interface UmsatzFormCheck {
    data class Valid(val fields: UmsatzFields) : UmsatzFormCheck
    data class Invalid(val problems: List<UmsatzFormProblem>) : UmsatzFormCheck
}

/**
 * The one parse-and-validate step of every dialog that enters an Umsatz by hand (Neuer Umsatz, Umsatz bearbeiten,
 * Umsatz zur Lücke, Umsätze erfassen in Prüfen). [amount] is the typed German amount, or null when the form has none.
 * [originalAmount] and [originalCurrency] are the optional Original Amount fields: both empty, or both filled.
 * Reports every field's problem at once, in field order (Betrag, Händler, Datum, Originalbetrag); an empty required
 * field says it is missing ("… fehlt."), a filled one that cannot be read says how to write it.
 */
fun checkUmsatzForm(
    date: String,
    merchant: String,
    amount: String? = null,
    originalAmount: String = "",
    originalCurrency: String = "",
): UmsatzFormCheck {
    val problems = mutableListOf<UmsatzFormProblem>()
    fun problem(field: UmsatzFormField, message: String) { problems += UmsatzFormProblem(field, message) }

    val cents = amount?.let { parseEuroCents(it) }
    when {
        amount == null -> {}
        amount.isBlank() -> problem(UmsatzFormField.AMOUNT, "Betrag fehlt.")
        cents == null || cents == 0L -> problem(UmsatzFormField.AMOUNT, "Betrag bitte als Zahl eingeben, z. B. 12,50.")
    }
    if (merchant.isBlank()) problem(UmsatzFormField.MERCHANT, "Händler fehlt.")
    val parsedDate = parseGermanOrIsoDate(date)
    when {
        date.isBlank() -> problem(UmsatzFormField.DATE, "Datum fehlt.")
        parsedDate == null -> problem(UmsatzFormField.DATE, "Datum bitte als $DATE_HINT eingeben.")
    }
    val original = when (val check = checkOriginalAmount(originalAmount, originalCurrency)) {
        is OriginalCheck.Invalid -> { problem(check.field, check.message); null }
        is OriginalCheck.Valid -> check.amount
    }
    if (problems.isNotEmpty() || parsedDate == null) return UmsatzFormCheck.Invalid(problems)
    return UmsatzFormCheck.Valid(UmsatzFields(parsedDate, merchant.trim(), cents, original))
}

private sealed interface OriginalCheck {
    data class Valid(val amount: OriginalAmountDto?) : OriginalCheck
    data class Invalid(val field: UmsatzFormField, val message: String) : OriginalCheck
}

private fun checkOriginalAmount(amount: String, currency: String): OriginalCheck {
    val code = currency.trim().uppercase()
    if (amount.isBlank() && code.isEmpty()) return OriginalCheck.Valid(null)
    if (amount.isBlank() || code.isEmpty()) {
        // Marks the one left empty.
        val missing = if (amount.isBlank()) UmsatzFormField.ORIGINAL_AMOUNT else UmsatzFormField.ORIGINAL_CURRENCY
        return OriginalCheck.Invalid(missing, "Originalbetrag und Währung bitte zusammen angeben.")
    }
    // The currency first: it decides how many decimals the amount may have.
    originalAmountProblem(OriginalAmountDto(1, code))?.let { return OriginalCheck.Invalid(UmsatzFormField.ORIGINAL_CURRENCY, it) }
    val minor = parseMinorUnits(amount, code)
        ?: return OriginalCheck.Invalid(UmsatzFormField.ORIGINAL_AMOUNT, "Originalbetrag bitte als Zahl eingeben, z. B. 12,50.")
    val parsed = OriginalAmountDto(minor, code)
    return originalAmountProblem(parsed)?.let { OriginalCheck.Invalid(UmsatzFormField.ORIGINAL_AMOUNT, it) } ?: OriginalCheck.Valid(parsed)
}
