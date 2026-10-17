package kontor.server

import kontor.shared.SelectorType
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/**
 * The Sparkasse's sending domain, used unless `KONTOR_BANK_DOMAIN` names another (see `Main.kt`). A Transaction Email
 * must carry a DKIM pass for it or one of its subdomains.
 */
const val DEFAULT_BANK_DOMAIN = "sparkasse.de"

/** The label Kontor adds to every Transaction Email it has recorded (ADR-0003). Never removed, never read back. */
const val IMPORTED_LABEL = "Kontor/Imported"

/** One message as the Mailbox lists it; the body is fetched separately. */
data class MailboxMessage(
    /** Opaque handle only the [Mailbox] that issued it understands (an IMAP UID, say). */
    val handle: String,
    /** The RFC 5322 Message-ID. The sole deduplication key. */
    val messageId: String,
    val receivedAt: Instant,
    /** Domains for which the receiving server recorded a DKIM pass (the `d=` of passing signatures). */
    val dkimPassDomains: Set<String>,
) {
    /** True if a passing signature is from [domain] itself or a subdomain of it (`mail.sparkasse.de`, never `evilsparkasse.de`). */
    fun dkimPass(domain: String): Boolean = dkimPassDomains.any {
        it.equals(domain, ignoreCase = true) || it.endsWith(".$domain", ignoreCase = true)
    }
}

/**
 * The Mailbox port. Implemented by the IMAP adapter against Gmail (ticket #5) and by an in-memory fake in tests.
 * Calls may block; the Pull service runs them off the request threads.
 *
 * Implementations must never return messages from the Spam folder.
 */
interface Mailbox {
    /** Messages matching [type]/[selector] (a label name, or a sender address) received on or after [since]. */
    fun list(type: SelectorType, selector: String, since: LocalDate): List<MailboxMessage>

    /** The complete raw RFC 5322 message. */
    fun fetchRaw(message: MailboxMessage): String

    /** Adds [label]; removes none of the message's labels. */
    fun addLabel(message: MailboxMessage, label: String)

    /** Succeeds if the Mailbox can be reached and the credentials work; otherwise throws with a message safe to show. */
    fun checkConnection() {}
}
