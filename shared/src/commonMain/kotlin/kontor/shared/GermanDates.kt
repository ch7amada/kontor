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
