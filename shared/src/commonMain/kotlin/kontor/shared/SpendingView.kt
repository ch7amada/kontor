package kontor.shared

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.YearMonth
import kotlinx.datetime.plus

private val germanMonths = listOf(
    "Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember",
)

/** `2026-10` as `Oktober 2026`. */
fun germanMonthLabel(month: YearMonth): String = "${germanMonths[month.month.ordinal]} ${month.year}"

fun previousMonth(month: YearMonth): YearMonth = month.plus(-1, DateTimeUnit.MONTH)

fun nextMonth(month: YearMonth): YearMonth = month.plus(1, DateTimeUnit.MONTH)

/** Months after the server's current month hold nothing yet, so the switcher stops there. */
fun canGoToNextMonth(month: YearMonth, current: YearMonth): Boolean = month < current

/** Each bar's length as a share of the longest bar (0..1); the longest category fills the track. */
fun barFractions(categories: List<CategorySpendingDto>): List<Float> {
    val max = categories.maxOfOrNull { it.spentCents } ?: return emptyList()
    return categories.map { it.spentCents.toFloat() / max.toFloat() }
}

/** [part] of [total] in whole percent, rounded half up; 0 for an empty total. */
fun sharePercent(part: Long, total: Long): Int = if (total <= 0) 0 else ((part * 100 + total / 2) / total).toInt()

/** The Prüfen line on Übersicht: how many emails wait for a decision. */
fun reviewWaitingLabel(count: Int): String = when (count) {
    0 -> "Keine E-Mails warten in Prüfen"
    1 -> "1 E-Mail wartet in Prüfen"
    else -> "$count E-Mails warten in Prüfen"
}

/** The text a screen reader gets for one bar: `Lebensmittel: 123,45 €, 25 % der Ausgaben`. */
fun describeCategorySpending(category: CategorySpendingDto, totalCents: Long): String =
    "${category.name}: ${formatEuro(category.spentCents)}, ${sharePercent(category.spentCents, totalCents)} % der Ausgaben"
