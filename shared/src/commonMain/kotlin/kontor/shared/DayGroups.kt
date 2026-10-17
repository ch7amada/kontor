package kontor.shared

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** The Transactions of one calendar day. */
data class DayGroup(val date: LocalDate, val transactions: List<TransactionDto>)

/** Groups by day, newest day first; the order of Transactions within a day is kept. */
fun groupByDay(transactions: List<TransactionDto>): List<DayGroup> =
    transactions.groupBy { it.date }
        .map { (date, items) -> DayGroup(date, items) }
        .sortedByDescending { it.date }

private val weekdays = listOf("Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag")
private val months = listOf(
    "Januar", "Februar", "März", "April", "Mai", "Juni",
    "Juli", "August", "September", "Oktober", "November", "Dezember",
)

/** "Heute", "Gestern", otherwise e.g. "Mittwoch, 14. Oktober" (with the year when it is not [today]'s year). */
fun formatDayLabel(date: LocalDate, today: LocalDate): String {
    if (date == today) return "Heute"
    if (date.plus(1, DateTimeUnit.DAY) == today) return "Gestern"
    val label = "${weekdays[date.dayOfWeek.ordinal]}, ${date.day}. ${months[date.month.ordinal]}"
    return if (date.year == today.year) label else "$label ${date.year}"
}
