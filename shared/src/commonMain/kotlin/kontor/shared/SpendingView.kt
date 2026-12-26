package kontor.shared

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.YearMonth
import kotlinx.datetime.plus
import kotlin.math.abs

private val germanMonths = listOf(
    "Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember",
)

/** `2026-10` as `Oktober 2026`. */
fun germanMonthLabel(month: YearMonth): String = "${germanMonths[month.month.ordinal]} ${month.year}"

fun previousMonth(month: YearMonth): YearMonth = month.plus(-1, DateTimeUnit.MONTH)

fun nextMonth(month: YearMonth): YearMonth = month.plus(1, DateTimeUnit.MONTH)

/** Months after the server's current month hold nothing yet, so the switcher stops there. */
fun canGoToNextMonth(month: YearMonth, current: YearMonth): Boolean = month < current

/** Each bar's length as a share of the longest bar by magnitude (0..1); the largest category fills the track. */
fun barFractions(categories: List<CategorySpendingDto>): List<Float> {
    val max = categories.maxOfOrNull { abs(it.netCents) } ?: return emptyList()
    if (max == 0L) return categories.map { 0f }
    return categories.map { abs(it.netCents).toFloat() / max.toFloat() }
}

/** [part] of [total] in whole percent, rounded half up; 0 for an empty total. */
fun sharePercent(part: Long, total: Long): Int = if (total <= 0) 0 else ((part * 100 + total / 2) / total).toInt()

/** The Category's whole-percent share of its side (Einnahmen when positive, Ausgaben when negative). */
fun categorySharePercent(category: CategorySpendingDto, incomeCents: Long, expenseCents: Long): Int =
    if (category.netCents > 0) sharePercent(category.netCents, incomeCents) else sharePercent(-category.netCents, expenseCents)

/** The Prüfen line on Übersicht: how many emails wait for a decision. */
fun reviewWaitingLabel(count: Int): String = when (count) {
    0 -> "Keine E-Mails warten in Prüfen"
    1 -> "1 E-Mail wartet in Prüfen"
    else -> "$count E-Mails warten in Prüfen"
}

/** The text a screen reader gets for one bar: e.g. `Lebensmittel: -123,45 €, 25 % der Ausgaben`. */
fun describeCategorySpending(category: CategorySpendingDto, incomeCents: Long, expenseCents: Long): String {
    val share = categorySharePercent(category, incomeCents, expenseCents)
    val side = if (category.netCents > 0) "Einnahmen" else "Ausgaben"
    return "${category.name}: ${formatSignedEuro(category.netCents)}, $share % der $side"
}
