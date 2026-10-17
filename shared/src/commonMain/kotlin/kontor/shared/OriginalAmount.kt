package kontor.shared

import kotlinx.serialization.Serializable

/**
 * The Original Amount of a Transaction: what it was charged in when that was not EUR, kept for reference only (totals
 * always use the EUR amount). [amountMinor] is the positive magnitude in the currency's minor units (cents for USD,
 * yen for JPY, see [currencyDecimals]); [currency] is the ISO 4217 code, three uppercase letters, never `EUR`.
 */
@Serializable
data class OriginalAmountDto(val amountMinor: Long, val currency: String)

private val currencyCode = Regex("^[A-Z]{3}$")

/** Why [amount] is not a valid Original Amount, in German; null if it is. The one rule both server and apps check. */
fun originalAmountProblem(amount: OriginalAmountDto): String? = when {
    !currencyCode.matches(amount.currency) -> "Währung bitte als ISO-Code aus drei Großbuchstaben eingeben, z. B. USD."
    amount.currency == "EUR" -> "Ein Originalbetrag ist nur für Fremdwährungen nötig, nicht für EUR."
    amount.amountMinor <= 0 -> "Der Originalbetrag muss größer als 0 sein."
    else -> null
}

private val noMinorUnits = setOf("BIF", "CLP", "DJF", "GNF", "ISK", "JPY", "KMF", "KRW", "PYG", "RWF", "UGX", "UYI", "VND", "VUV", "XAF", "XOF", "XPF")
private val threeMinorDigits = setOf("BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND")

/** How many decimal places [currency]'s minor unit has (ISO 4217): 0 for JPY, 3 for KWD, 2 otherwise. */
fun currencyDecimals(currency: String): Int = when (currency) {
    in noMinorUnits -> 0
    in threeMinorDigits -> 3
    else -> 2
}

/** `OriginalAmountDto(1500, "USD")` as `15,00 USD`, `OriginalAmountDto(1500, "JPY")` as `1.500 JPY`. */
fun formatOriginalAmount(amount: OriginalAmountDto): String {
    val decimals = currencyDecimals(amount.currency)
    var factor = 1L
    repeat(decimals) { factor *= 10 }
    val whole = (amount.amountMinor / factor).toString().reversed().chunked(3).joinToString(".").reversed()
    val fraction = if (decimals == 0) "" else "," + (amount.amountMinor % factor).toString().padStart(decimals, '0')
    return "$whole$fraction ${amount.currency}"
}

/**
 * Parses a positive German-format amount in [currency] (`12,5` USD is 1250, `1.500` JPY is 1500) to minor units, with
 * integer arithmetic only. Null for anything else, including more decimals than the currency has.
 */
fun parseMinorUnits(input: String, currency: String): Long? {
    val decimals = currencyDecimals(currency)
    if (decimals == 2) return parseEuroCents(input)
    val text = input.trim()
    val pattern = if (decimals == 0) Regex("""^(\d{1,3}(\.\d{3})+|\d+)$""") else Regex("""^(\d{1,3}(\.\d{3})+|\d+)?(,\d{1,$decimals})?$""")
    if (text.none { it.isDigit() } || !pattern.matches(text)) return null
    val whole = text.substringBefore(',').replace(".", "").ifEmpty { "0" }.toLongOrNull() ?: return null
    val fraction = text.substringAfter(',', "").padEnd(decimals, '0').ifEmpty { "0" }.toLong()
    var factor = 1L
    repeat(decimals) { factor *= 10 }
    if (whole > (Long.MAX_VALUE - fraction) / factor) return null
    return whole * factor + fraction
}
