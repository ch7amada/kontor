package kontor.shared

/** Formats euro cents in German notation, e.g. `-1.234,56 €`. Integer arithmetic only. */
fun formatEuro(cents: Long): String {
    val euros = cents / 100
    val rest = cents % 100
    val negative = cents < 0
    val absEuros = if (euros < 0) -euros else euros
    val absRest = if (rest < 0) -rest else rest
    val grouped = absEuros.toString().reversed().chunked(3).joinToString(".").reversed()
    return (if (negative) "-" else "") + grouped + "," + absRest.toString().padStart(2, '0') + " €"
}

/** Formats euro cents with an explicit `+` for positive amounts, e.g. `+2.450,00 €`, `-12,34 €`, `0,00 €`. */
fun formatSignedEuro(cents: Long): String = if (cents > 0) "+" + formatEuro(cents) else formatEuro(cents)

private val germanAmount = Regex("""^(\d{1,3}(\.\d{3})+|\d+)?(,\d{1,2})?$""")

/**
 * Parses a positive German-format amount (`12`, `12,5`, `1.234,56`) to cents without any
 * floating-point step. Returns null for anything else, including more than two decimals and overflow.
 */
fun parseEuroCents(input: String): Long? {
    val text = input.trim()
    if (text.isEmpty() || text.none { it.isDigit() } || !germanAmount.matches(text)) return null
    val euroPart = text.substringBefore(',').replace(".", "")
    val centPart = text.substringAfter(',', "").padEnd(2, '0')
    val euros = if (euroPart.isEmpty()) 0L else euroPart.toLongOrNull() ?: return null
    if (euros > (Long.MAX_VALUE - 99) / 100) return null
    return euros * 100 + centPart.toLong()
}
