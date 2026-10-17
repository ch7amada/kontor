package kontor.shared

import kotlinx.datetime.LocalDate

/** The hint every date field shows; [parseGermanOrIsoDate] also takes ISO dates. */
const val DATE_HINT = "TT.MM.JJJJ"

/** The checked fields of a manual Umsatz form. [amountCents] is null for a form without an amount field (a Lücke fixes it). */
data class UmsatzFields(val date: LocalDate, val merchant: String, val amountCents: Long?)

/** The outcome of [checkUmsatzForm]: the parsed fields, or the German message to show next to the form. */
sealed interface UmsatzFormCheck {
    data class Valid(val fields: UmsatzFields) : UmsatzFormCheck
    data class Invalid(val message: String) : UmsatzFormCheck
}

/**
 * The one parse-and-validate step of every dialog that enters an Umsatz by hand (Neuer Umsatz, Umsatz bearbeiten,
 * Umsatz zur Lücke, Umsätze erfassen in Prüfen). [amount] is the typed German amount, or null when the form has none.
 * Checks in field order: Betrag, Händler, Datum.
 */
fun checkUmsatzForm(date: String, merchant: String, amount: String? = null): UmsatzFormCheck {
    val cents = amount?.let { parseEuroCents(it) }
    if (amount != null && (cents == null || cents == 0L)) return UmsatzFormCheck.Invalid("Betrag bitte als Zahl eingeben, z. B. 12,50.")
    if (merchant.isBlank()) return UmsatzFormCheck.Invalid("Händler fehlt.")
    val parsedDate = parseGermanOrIsoDate(date) ?: return UmsatzFormCheck.Invalid("Datum bitte als $DATE_HINT eingeben.")
    return UmsatzFormCheck.Valid(UmsatzFields(parsedDate, merchant.trim(), cents))
}
