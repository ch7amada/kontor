package kontor.core

import jakarta.mail.BodyPart
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.internet.ContentType
import jakarta.mail.internet.MimeMessage
import java.nio.charset.Charset
import java.util.Properties

/** One `<Merchant>: <signed amount> EUR` line. [cents] is negative for outgoing. */
data class ExtractedLine(val merchant: String, val cents: Long)

sealed interface Extraction {
    /** Every line read, plus the `Neuer Saldo`. */
    data class Readable(val lines: List<ExtractedLine>, val balanceCents: Long) : Extraction

    /** Anything at all could not be read: the whole email goes to Review. */
    data object Unreadable : Extraction
}

private val header = Regex("""^auf dem Konto \*\S+ wurden folgende Umsätze verbucht:$""")
private val balanceLine = Regex("""^Neuer Saldo:\s*([-−+]?)\s*(\S+)\s+EUR$""")
private val transactionLine = Regex("""^(.+):\s*([-−+]?)\s*(\S+)\s+EUR$""")

/**
 * Reads a Sparkasse Kontowecker email: the greeting, the `auf dem Konto *NNNN ...` line, one or more
 * Transaction lines and the Balance line `Neuer Saldo: <amount> EUR`. All-or-nothing: any unreadable line or a missing
 * Balance line makes the whole email [Extraction.Unreadable]. Amounts are parsed with integer arithmetic only.
 */
fun extract(raw: String): Extraction {
    val text = plainText(raw) ?: return Extraction.Unreadable
    val lines = text.replace('\u00A0', ' ').lines().map { it.trim() }
    val start = lines.indexOfFirst { header.matches(it) }
    if (start < 0) return Extraction.Unreadable

    val transactions = mutableListOf<ExtractedLine>()
    for (line in lines.drop(start + 1)) {
        if (line.isEmpty()) continue
        balanceLine.matchEntire(line)?.let { match ->
            val balance = signedCents(match.groupValues[1], match.groupValues[2]) ?: return Extraction.Unreadable
            return if (transactions.isEmpty()) Extraction.Unreadable else Extraction.Readable(transactions, balance)
        }
        val match = transactionLine.matchEntire(line) ?: return Extraction.Unreadable
        val cents = signedCents(match.groupValues[2], match.groupValues[3]) ?: return Extraction.Unreadable
        if (cents == 0L) return Extraction.Unreadable
        transactions += ExtractedLine(match.groupValues[1].trim(), cents)
    }
    return Extraction.Unreadable // no Balance line
}

private fun signedCents(sign: String, amount: String): Long? {
    val magnitude = parseEuroCents(amount) ?: return null
    return if (sign == "-" || sign == "−") -magnitude else magnitude
}

/** The first `text/plain` body of the MIME message, decoded; null if there is none or the message is malformed. */
internal fun plainText(raw: String): String? = runCatching {
    val message = MimeMessage(Session.getInstance(Properties()), raw.byteInputStream(Charsets.UTF_8))
    firstPlain(message)
}.getOrNull()

private fun firstPlain(part: Part): String? {
    if (part.isMimeType("text/plain")) {
        // Fallback to reading the decoded input stream directly in case Android's classloader lacks mailcap handlers.
        return (runCatching { part.content as? String }.getOrNull()) ?: readTextStream(part)
    }
    if (part.isMimeType("multipart/*")) {
        val multipart = part.content as? Multipart ?: return null
        for (i in 0 until multipart.count) {
            val body: BodyPart = multipart.getBodyPart(i)
            firstPlain(body)?.let { return it }
        }
    }
    return null
}

private fun readTextStream(part: Part): String? = runCatching {
    val charset = runCatching { ContentType(part.contentType).getParameter("charset")?.let(Charset::forName) }.getOrNull() ?: Charsets.UTF_8
    part.inputStream.use { it.readBytes().toString(charset) }
}.getOrNull()
