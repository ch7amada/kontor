package kontor.shared

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** Money is always a [Long] count of euro cents; there is no floating-point amount anywhere in the API. */

@Serializable
enum class Direction { OUT, IN }

@Serializable
enum class Origin { EMAIL, MANUAL }

@Serializable
data class AccountDto(val id: Long, val name: String)

/** Create a manual Transaction. [amountCents] is the positive magnitude; [direction] decides the sign. */
@Serializable
data class CreateTransactionRequest(
    val accountId: Long,
    val date: LocalDate,
    val amountCents: Long,
    val direction: Direction,
    val merchant: String,
    val note: String? = null,
)

/** [amountCents] is signed: negative for outgoing, positive for incoming. */
@Serializable
data class TransactionDto(
    val id: Long,
    val accountId: Long,
    val date: LocalDate,
    val amountCents: Long,
    val direction: Direction,
    val merchant: String,
    val note: String? = null,
    val origin: Origin,
    val createdAt: Instant,
)

@Serializable
data class ApiError(val message: String)

/** Nightly database backup state. Both fields are null until the first attempt of that kind. */
@Serializable
data class BackupStatusDto(
    val lastSuccessAt: Instant? = null,
    val lastErrorAt: Instant? = null,
    val lastError: String? = null,
)

/** `GET /api/status`: server health. Backup and Mailbox sections. */
@Serializable
data class StatusDto(
    val backup: BackupStatusDto,
    val mailbox: MailboxStatusDto = MailboxStatusDto(),
    /** A live check of the Mailbox connection; null while no Mailbox is configured. */
    val mailboxConnection: MailboxConnectionDto? = null,
)
