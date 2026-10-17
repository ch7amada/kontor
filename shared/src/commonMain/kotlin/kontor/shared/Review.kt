package kontor.shared

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** A Transaction Email waiting in Review (`GET /api/review/emails`). */
@Serializable
data class ReviewEmailDto(
    val id: Long,
    /** When the email arrived in the Mailbox. */
    val receivedAt: Instant,
    /** The Account of the Import Rule that matched it; the default Account when resolving. */
    val accountId: Long,
    val subject: String? = null,
    /** The original email text: the plain-text body, or the whole raw message when no body can be decoded. */
    val text: String,
)

/** One hand-entered Transaction of a resolved email. [amountCents] is the positive magnitude; [direction] decides the sign. */
@Serializable
data class ResolveTransactionRequest(
    val date: LocalDate,
    val amountCents: Long,
    val direction: Direction,
    val merchant: String,
    val note: String? = null,
    val originalAmount: OriginalAmountDto? = null,
)

/** Resolve an email in Review into one or more Transactions on [accountId] (`POST /api/review/emails/{id}/transactions`). */
@Serializable
data class ResolveEmailRequest(
    val accountId: Long,
    val transactions: List<ResolveTransactionRequest>,
)
