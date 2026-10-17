package kontor.shared

import kotlinx.datetime.LocalDate

/** The hint every date field shows; [parseGermanOrIsoDate] also takes ISO dates. */
const val DATE_HINT = "TT.MM.JJJJ"

/**
 * The checked fields of a manual Umsatz form. [amountCents] is null for a form without an amount field (a Lücke fixes
 * it); [originalAmount] is null when the owner left both Original Amount fields empty.
 */
data class UmsatzFields(val date: LocalDate, val merchant: String, val amountCents: Long?, val originalAmount: OriginalAmountDto? = null)

/** The outcome of [checkUmsatzForm]: the parsed fields, or the German message to show next to the form. */
sealed interface UmsatzFormCheck {
    data class Valid(val fields: UmsatzFields) : UmsatzFormCheck
    data class Invalid(val message: String) : UmsatzFormCheck
}

/**
 * The one parse-and-validate step of every dialog that enters an Umsatz by hand (Neuer Umsatz, Umsatz bearbeiten,
 * Umsatz zur Lücke, Umsätze erfassen in Prüfen). [amount] is the typed German amount, or null when the form has none.
 * [originalAmount] and [originalCurrency] are the optional Original Amount fields: both empty, or both filled.
 * Checks in field order: Betrag, Händler, Datum, Originalbetrag.
 */
fun checkUmsatzForm(
    date: String,
    merchant: String,
    amount: String? = null,
    originalAmount: String = "",
    originalCurrency: String = "",
): UmsatzFormCheck {
    val cents = amount?.let { parseEuroCents(it) }
    if (amount != null && (cents == null || cents == 0L)) return UmsatzFormCheck.Invalid("Betrag bitte als Zahl eingeben, z. B. 12,50.")
    if (merchant.isBlank()) return UmsatzFormCheck.Invalid("Händler fehlt.")
    val parsedDate = parseGermanOrIsoDate(date) ?: return UmsatzFormCheck.Invalid("Datum bitte als $DATE_HINT eingeben.")
    val original = when (val check = checkOriginalAmount(originalAmount, originalCurrency)) {
        is OriginalCheck.Invalid -> return UmsatzFormCheck.Invalid(check.message)
        is OriginalCheck.Valid -> check.amount
    }
    return UmsatzFormCheck.Valid(UmsatzFields(parsedDate, merchant.trim(), cents, original))
}

private sealed interface OriginalCheck {
    data class Valid(val amount: OriginalAmountDto?) : OriginalCheck
    data class Invalid(val message: String) : OriginalCheck
}

private fun checkOriginalAmount(amount: String, currency: String): OriginalCheck {
    val code = currency.trim().uppercase()
    if (amount.isBlank() && code.isEmpty()) return OriginalCheck.Valid(null)
    if (amount.isBlank() || code.isEmpty()) return OriginalCheck.Invalid("Originalbetrag und Währung bitte zusammen angeben.")
    // The currency first: it decides how many decimals the amount may have.
    originalAmountProblem(OriginalAmountDto(1, code))?.let { return OriginalCheck.Invalid(it) }
    val minor = parseMinorUnits(amount, code) ?: return OriginalCheck.Invalid("Originalbetrag bitte als Zahl eingeben, z. B. 12,50.")
    val parsed = OriginalAmountDto(minor, code)
    return originalAmountProblem(parsed)?.let { OriginalCheck.Invalid(it) } ?: OriginalCheck.Valid(parsed)
}
