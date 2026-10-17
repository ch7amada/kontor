package kontor.shared

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** What an Importregel selects Transaction Emails by. */
@Serializable
enum class SelectorType { LABEL, SENDER }

/** An Import Rule: which emails to import, the Account their Transactions belong to, and the Backfill start date. */
@Serializable
data class ImportRuleDto(
    val id: Long,
    val selectorType: SelectorType,
    val selector: String,
    val accountId: Long,
    val startDate: LocalDate,
)

/** Create or replace an Import Rule (`POST /api/import-rules`, `PUT /api/import-rules/{id}`). */
@Serializable
data class ImportRuleRequest(
    val selectorType: SelectorType,
    val selector: String,
    val accountId: Long,
    val startDate: LocalDate,
)

/** What one Pull did (`POST /api/pull`). Counts are for this Pull only. */
@Serializable
data class PullResultDto(
    /** Transaction Emails recorded for the first time. */
    val newEmails: Int = 0,
    /** Transactions created from them. */
    val transactions: Int = 0,
    /** New emails that could not be read and went to Review (they created no Transactions). */
    val unreadable: Int = 0,
    /** Emails ignored because the bank's DKIM check did not pass. */
    val skippedDkim: Int = 0,
)

/** Mailbox section of `GET /api/status`. */
@Serializable
data class MailboxStatusDto(
    /** False while the server has no Mailbox connection configured. */
    val configured: Boolean = false,
    /** When the last Pull finished (successfully or not). */
    val lastPullAt: Instant? = null,
    /** Set when the last Pull failed on any Import Rule; cleared by the next fully successful Pull. */
    val lastError: String? = null,
    /** Emails in Review (ProcessedEmail state in-review). */
    val reviewCount: Int = 0,
    /** Emails the last Pull (scheduled or on demand) skipped because they carried no DKIM pass for the bank's domain. */
    val lastSkippedDkim: Int = 0,
    /** The domains those skipped emails did pass DKIM for, sorted: shows a wrong `KONTOR_BANK_DOMAIN` at a glance. */
    val lastSkippedDomains: List<String> = emptyList(),
)

/** Whether the Postfach can be reached right now with the configured credentials (`GET /api/status`, `mailboxConnection`). */
@Serializable
data class MailboxConnectionDto(
    val ok: Boolean,
    /** Why not, in German; never contains credentials. */
    val error: String? = null,
)
