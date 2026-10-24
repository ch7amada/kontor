package kontor.shared

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Serializable
enum class GapState { OPEN, FILLED, ACKNOWLEDGED }

/**
 * A Gap (Lücke): the Balance one Transaction Email reported differs from the previous Balance plus its Transactions.
 * [missingCents] is signed like a Transaction amount (negative: money left the Account unseen) and is what a
 * manual Transaction has to amount to for the Gap to be filled. The range runs from the previous Balance's date
 * ([fromDate]) to the email's date ([toDate]).
 */
@Serializable
data class GapDto(
    val id: Long,
    val accountId: Long,
    val fromDate: LocalDate,
    val toDate: LocalDate,
    val missingCents: Long,
    val state: GapState,
    val createdAt: Instant,
    /** When it was filled or acknowledged; null while open. */
    val resolvedAt: Instant? = null,
)

/**
 * The Balance of one Account as its latest Transaction Email reported it, plus the Transactions entered in Prüfen for
 * emails received after it; null if no email has reported one yet.
 */
@Serializable
data class AccountBalanceDto(
    val accountId: Long,
    val name: String,
    val balanceCents: Long? = null,
    /** The date of the email that reported it, or of the latest email resolved in Prüfen after it. */
    val asOf: LocalDate? = null,
    val kind: AccountKind? = null,
)

/** `GET /api/overview[?month=2026-10]`: the Übersicht data. [spending] is for the requested month (default: the current one). */
@Serializable
data class OverviewDto(
    val balances: List<AccountBalanceDto> = emptyList(),
    val openGaps: List<GapDto> = emptyList(),
    val spending: SpendingDto? = null,
)
