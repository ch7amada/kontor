package kontor.core

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlin.math.abs

private val germanMonths = listOf(
    "Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember",
)

/** `2026-10` as `Oktober 2026`. */
fun germanMonthLabel(month: YearMonth): String = "${germanMonths[month.month.ordinal]} ${month.year}"

/** `2026-09-15..2026-10-14` as `15.09.2026 – 14.10.2026`, or `15.09.2026` when start and end match. */
fun germanDateRangeLabel(from: LocalDate, to: LocalDate): String =
    if (from == to) formatGermanDate(from) else "${formatGermanDate(from)} – ${formatGermanDate(to)}"

/** Inclusive length of `[from]..[to]` in German: `1 Tag` or `30 Tage`. */
fun germanDurationLabel(from: LocalDate, to: LocalDate): String {
    val days = from.daysUntil(to) + 1
    return if (days == 1) "1 Tag" else "$days Tage"
}

/** Empty-state text for [period] in the Übersicht balance card. */
fun spendingEmptyLabel(period: SpendingPeriod): String = when (period) {
    is SpendingPeriod.Month -> "Keine Umsätze in diesem Monat."
    is SpendingPeriod.CustomRange -> "Keine Umsätze in diesem Zeitraum."
}

enum class DateRangeFormField { FROM, TO }

data class DateRangeFormProblem(val field: DateRangeFormField, val message: String)

sealed interface DateRangeFormCheck {
    data class Valid(val from: LocalDate, val to: LocalDate) : DateRangeFormCheck
    data class Invalid(val problems: List<DateRangeFormProblem>) : DateRangeFormCheck
}

/** Parses and validates the Von/Bis fields of the custom overview duration dialog. */
fun checkDateRangeForm(from: String, to: String): DateRangeFormCheck {
    val problems = mutableListOf<DateRangeFormProblem>()
    val parsedFrom = parseGermanOrIsoDate(from)
    when {
        from.isBlank() -> problems += DateRangeFormProblem(DateRangeFormField.FROM, "Startdatum fehlt.")
        parsedFrom == null -> problems += DateRangeFormProblem(DateRangeFormField.FROM, "Datum bitte als $DATE_HINT eingeben.")
    }
    val parsedTo = parseGermanOrIsoDate(to)
    when {
        to.isBlank() -> problems += DateRangeFormProblem(DateRangeFormField.TO, "Enddatum fehlt.")
        parsedTo == null -> problems += DateRangeFormProblem(DateRangeFormField.TO, "Datum bitte als $DATE_HINT eingeben.")
    }
    if (parsedFrom != null && parsedTo != null && parsedFrom > parsedTo) {
        problems += DateRangeFormProblem(DateRangeFormField.TO, "Das Enddatum darf nicht vor dem Startdatum liegen.")
    }
    if (problems.isNotEmpty() || parsedFrom == null || parsedTo == null) {
        return DateRangeFormCheck.Invalid(problems)
    }
    return DateRangeFormCheck.Valid(parsedFrom, parsedTo)
}

fun previousMonth(month: YearMonth): YearMonth = month.plus(-1, DateTimeUnit.MONTH)

fun nextMonth(month: YearMonth): YearMonth = month.plus(1, DateTimeUnit.MONTH)

/** Months after the current month hold nothing yet, so the switcher stops there. */
fun canGoToNextMonth(month: YearMonth, current: YearMonth): Boolean = month < current

/** Each bar's length as a share of the longest bar by magnitude (0..1); the largest category fills the track. */
fun barFractions(categories: List<CategorySpending>): List<Float> {
    val max = categories.maxOfOrNull { abs(it.netCents) } ?: return emptyList()
    if (max == 0L) return categories.map { 0f }
    return categories.map { abs(it.netCents).toFloat() / max.toFloat() }
}

/** [part] of [total] in whole percent, rounded half up; 0 for an empty total. */
fun sharePercent(part: Long, total: Long): Int = if (total <= 0) 0 else ((part * 100 + total / 2) / total).toInt()

/** The Category's whole-percent share of its side (Einnahmen when positive, Ausgaben when negative). */
fun categorySharePercent(category: CategorySpending, incomeCents: Long, expenseCents: Long): Int =
    if (category.netCents > 0) sharePercent(category.netCents, incomeCents) else sharePercent(-category.netCents, expenseCents)

/** The Prüfen line on Übersicht: how many emails wait for a decision. */
fun reviewWaitingLabel(count: Int): String = when (count) {
    0 -> "Keine E-Mails warten in Prüfen"
    1 -> "1 E-Mail wartet in Prüfen"
    else -> "$count E-Mails warten in Prüfen"
}

/** The text a screen reader gets for one bar: e.g. `Lebensmittel: -123,45 €, 25 % der Ausgaben`. */
fun describeCategorySpending(category: CategorySpending, incomeCents: Long, expenseCents: Long): String {
    val share = categorySharePercent(category, incomeCents, expenseCents)
    val side = if (category.netCents > 0) "Einnahmen" else "Ausgaben"
    return "${category.name}: ${formatSignedEuro(category.netCents)}, $share % der $side"
}
