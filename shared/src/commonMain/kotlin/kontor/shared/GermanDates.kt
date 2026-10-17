package kontor.shared

import kotlinx.datetime.LocalDate

/** `2026-03-01` as `01.03.2026`. */
fun formatGermanDate(date: LocalDate): String =
    "${date.day.toString().padStart(2, '0')}.${(date.month.ordinal + 1).toString().padStart(2, '0')}.${date.year}"

private val germanDate = Regex("""^(\d{1,2})\.(\d{1,2})\.(\d{4})$""")

/** Parses `01.03.2026` or `2026-03-01`; null for anything else, including dates that do not exist. */
fun parseGermanOrIsoDate(input: String): LocalDate? {
    val text = input.trim()
    val match = germanDate.matchEntire(text)
    return runCatching {
        if (match != null) {
            val (d, m, y) = match.destructured
            LocalDate(y.toInt(), m.toInt(), d.toInt())
        } else {
            LocalDate.parse(text)
        }
    }.getOrNull()
}

private val monthNames = listOf(
    "Januar", "Februar", "März", "April", "Mai", "Juni",
    "Juli", "August", "September", "Oktober", "November", "Dezember",
)

private val monthKeyPattern = Regex("""^(\d{4})-(0[1-9]|1[0-2])$""")

/** The month filter value of [date] as the API takes it: `2026-03`. */
fun monthKey(date: LocalDate): String = "${date.year}-${(date.month.ordinal + 1).toString().padStart(2, '0')}"

/** `2026-03` as `März 2026`; the input unchanged if it is not a month key. */
fun formatMonthLabel(monthKey: String): String {
    val match = monthKeyPattern.matchEntire(monthKey) ?: return monthKey
    val (year, month) = match.destructured
    return "${monthNames[month.toInt() - 1]} $year"
}
