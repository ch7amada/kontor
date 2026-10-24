package kontor.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kontor.shared.AccountBalanceDto
import kontor.shared.GapDto
import kontor.shared.GapState
import kontor.shared.OverviewDto
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.notInSubQuery
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * One Balance in an Account's sequence, in the order its email was received. [booked] is the sum of the Transactions
 * Extraction read from that email, as stored with the Balance (not the live rows, which the owner may have deleted).
 */
private class BalanceStep(val emailId: Long, val receivedAt: Instant, val date: LocalDate, val balance: Long, val booked: Long)

/** The Account's Balances in received order (ties broken by recording order). */
private fun JdbcTransaction.sequence(accountId: Long): List<BalanceStep> =
    BalanceSnapshots.innerJoin(ProcessedEmails).select(BalanceSnapshots.columns + ProcessedEmails.receivedAt)
        .where { BalanceSnapshots.accountId eq accountId }
        .map {
            BalanceStep(
                it[BalanceSnapshots.emailId], Instant.parse(it[ProcessedEmails.receivedAt]), LocalDate.parse(it[BalanceSnapshots.date]),
                it[BalanceSnapshots.cents], it[BalanceSnapshots.bookedCents] ?: 0L,
            )
        }
        .sortedWith(compareBy({ it.receivedAt }, { it.emailId }))

/**
 * The Gap check for the email whose Balance was just recorded: previous Balance + this email's Transactions (+ those
 * entered in Review in between, see [bookedInReviewBetween]) must equal this email's Balance. The previous Balance is
 * the one of the latest email received before it, so an email a Pull delivers late is slotted into its place in
 * received order, not treated as the newest.
 *
 * - The first email of an Account only sets the starting Balance: no check.
 * - A late email also changes what its successor is checked against. The successor's Gap is therefore re-decided
 *   (see [recheck]).
 *
 * A Gap is recorded at most once per email (unique email id) and covers the dates from the previous Balance's
 * date to this email's date.
 */
internal fun JdbcTransaction.checkGaps(accountId: Long, emailId: Long, now: Instant) {
    val steps = sequence(accountId)
    val index = steps.indexOfFirst { it.emailId == emailId }
    check(index >= 0)
    checkStep(accountId, steps.getOrNull(index - 1), steps[index], now)
    steps.getOrNull(index + 1)?.let { successor -> recheck(accountId, steps[index], successor, now) }
}

/**
 * The email [emailId], which recorded no Balance, was resolved in Review into Transactions on [accountId]. They change
 * what the next Balance on that Account is checked against, so that one is re-decided like a late email's successor.
 */
internal fun JdbcTransaction.recheckAfterReview(accountId: Long, emailId: Long, now: Instant) {
    val email = emailOrder(emailId)
    val steps = sequence(accountId)
    val index = steps.indexOfFirst { emailOrderOf(it) > email }
    if (index > 0) recheck(accountId, steps[index - 1], steps[index], now)
}

/**
 * Re-decides [step]'s Gap after what it is checked against changed: an `OPEN` one is dropped and re-computed (it may
 * have been caused by exactly what changed); a filled or acknowledged one is the owner's decision and stays as it is.
 */
private fun JdbcTransaction.recheck(accountId: Long, previous: BalanceStep, step: BalanceStep, now: Instant) {
    val existing = Gaps.selectAll().where { Gaps.emailId eq step.emailId }.singleOrNull()
    if (existing == null || existing[Gaps.state] == GapState.OPEN.name) {
        Gaps.deleteWhere { Gaps.emailId eq step.emailId }
        checkStep(accountId, previous, step, now)
    }
}

private fun JdbcTransaction.checkStep(accountId: Long, previous: BalanceStep?, step: BalanceStep, now: Instant) {
    if (previous == null) return
    val missing = step.balance - (previous.balance + step.booked + bookedInReviewBetween(accountId, previous, step))
    if (missing == 0L) return
    if (!Gaps.selectAll().where { Gaps.emailId eq step.emailId }.empty()) return
    Gaps.insert {
        it[Gaps.accountId] = accountId
        it[fromDate] = previous.date.toString()
        it[toDate] = step.date.toString()
        it[missingCents] = missing
        it[state] = GapState.OPEN.name
        it[Gaps.emailId] = step.emailId
        it[createdAt] = now.toString()
    }
}

/** An email's place in received order (ties broken by recording order), as [sequence] sorts. */
private data class EmailOrder(val receivedAt: Instant, val emailId: Long) : Comparable<EmailOrder> {
    override fun compareTo(other: EmailOrder) = compareValuesBy(this, other, { it.receivedAt }, { it.emailId })
}

private fun emailOrderOf(step: BalanceStep) = EmailOrder(step.receivedAt, step.emailId)

private fun JdbcTransaction.emailOrder(emailId: Long) =
    EmailOrder(Instant.parse(ProcessedEmails.selectAll().where { ProcessedEmails.id eq emailId }.single()[ProcessedEmails.receivedAt]), emailId)

/**
 * The Transactions on [accountId] that the owner entered in Review for emails received between [previous] and [step]:
 * those emails recorded no Balance, so their Transactions are only in the ledger, and the bank's next Balance includes them.
 */
private fun JdbcTransaction.bookedInReviewBetween(accountId: Long, previous: BalanceStep, step: BalanceStep): Long {
    val after = emailOrderOf(previous)
    val before = emailOrderOf(step)
    return bookedInReview(accountId).filter { it.order > after && it.order < before }.sumOf { it.cents }
}

/** One Transaction on an Account that the owner entered in Review, with its email's place in received order. */
private class ReviewBooking(val order: EmailOrder, val cents: Long)

/** The Transactions on [accountId] entered in Review for emails that recorded no Balance. */
private fun JdbcTransaction.bookedInReview(accountId: Long): List<ReviewBooking> =
    Transactions.join(ProcessedEmails, JoinType.INNER, Transactions.emailId, ProcessedEmails.id)
        .select(Transactions.amountCents, ProcessedEmails.id, ProcessedEmails.receivedAt)
        .where { (Transactions.accountId eq accountId) and (ProcessedEmails.id notInSubQuery BalanceSnapshots.select(BalanceSnapshots.emailId)) }
        .map { ReviewBooking(EmailOrder(Instant.parse(it[ProcessedEmails.receivedAt]), it[ProcessedEmails.id]), it[Transactions.amountCents]) }

/**
 * The Account's current Balance: the latest one an email reported, plus the Transactions entered in Review for emails
 * received after it (the bank's next Balance will include them, see [bookedInReviewBetween]). It is then as of the
 * latest such email. Null while no email has reported a Balance.
 */
private fun JdbcTransaction.currentBalance(account: ResultRow): AccountBalanceDto {
    val accountId = account[Accounts.id]
    val latest = sequence(accountId).lastOrNull()
    val later = latest?.let { step -> bookedInReview(accountId).filter { it.order > emailOrderOf(step) } }.orEmpty()
    val asOf = (listOfNotNull(latest?.date) + later.map { it.order.receivedAt.toLocalDateTime(KONTOR_ZONE).date }).maxOrNull()
    return AccountBalanceDto(accountId, account[Accounts.name], latest?.balance?.plus(later.sumOf { it.cents }), asOf, account.accountKind())
}

/**
 * A manual Transaction of exactly the missing amount on the Gap's Account fills the oldest such open Gap.
 * Only manual Transactions are offered here (the caller), as imported ones are the bank's own Transactions.
 */
internal fun JdbcTransaction.fillGapFor(accountId: Long, signedCents: Long, transactionId: Long, now: Instant) {
    val gap = Gaps.selectAll()
        .where { (Gaps.accountId eq accountId) and (Gaps.state eq GapState.OPEN.name) and (Gaps.missingCents eq signedCents) }
        .orderBy(Gaps.toDate to SortOrder.ASC, Gaps.id to SortOrder.ASC)
        .firstOrNull() ?: return
    Gaps.update({ Gaps.id eq gap[Gaps.id] }) {
        it[state] = GapState.FILLED.name
        it[resolvedAt] = now.toString()
        it[fillingTransactionId] = transactionId
    }
}

/**
 * The manual Transaction [transactionId] no longer fills what it filled (it is deleted, or changed so that it no
 * longer matches): every Gap it filled is open again, as the money is missing from the ledger again.
 */
internal fun JdbcTransaction.reopenGapsFilledBy(transactionId: Long) {
    Gaps.update({ Gaps.fillingTransactionId eq transactionId }) {
        it[state] = GapState.OPEN.name
        it[resolvedAt] = null
        it[fillingTransactionId] = null
    }
}

private fun ResultRow.toGapDto() = GapDto(
    id = this[Gaps.id],
    accountId = this[Gaps.accountId],
    fromDate = LocalDate.parse(this[Gaps.fromDate]),
    toDate = LocalDate.parse(this[Gaps.toDate]),
    missingCents = this[Gaps.missingCents],
    state = GapState.valueOf(this[Gaps.state]),
    createdAt = Instant.parse(this[Gaps.createdAt]),
    resolvedAt = this[Gaps.resolvedAt]?.let(Instant::parse),
)

private fun JdbcTransaction.gaps(state: GapState? = null): List<GapDto> =
    Gaps.selectAll().apply { if (state != null) where { Gaps.state eq state.name } }
        .orderBy(Gaps.toDate to SortOrder.ASC, Gaps.id to SortOrder.ASC)
        .map { it.toGapDto() }

/** `GET /api/gaps[?state=OPEN|FILLED|ACKNOWLEDGED]`, `POST /api/gaps/{id}/acknowledge` and `GET /api/overview[?month=YYYY-MM]`. */
internal fun Route.gapRoutes(db: Database, clock: Clock) {
    get("/gaps") {
        val raw = call.request.queryParameters["state"]
        val state = raw?.let { s -> GapState.entries.firstOrNull { it.name.equals(s, ignoreCase = true) } ?: return@get call.respondError(HttpStatusCode.BadRequest, "Ungültiger Status") }
        call.respond(transaction(db) { gaps(state) })
    }
    post("/gaps/{id}/acknowledge") {
        val id = call.pathId("Lücke nicht gefunden") ?: return@post
        val result = transaction(db) {
            val gap = Gaps.selectAll().where { Gaps.id eq id }.singleOrNull() ?: return@transaction null
            if (gap[Gaps.state] == GapState.OPEN.name) {
                Gaps.update({ Gaps.id eq id }) {
                    it[state] = GapState.ACKNOWLEDGED.name
                    it[resolvedAt] = clock.now().toString()
                }
            }
            Gaps.selectAll().where { Gaps.id eq id }.single().toGapDto()
        }
        when {
            result == null -> call.respondError(HttpStatusCode.NotFound, "Lücke nicht gefunden")
            result.state == GapState.FILLED -> call.respondError(HttpStatusCode.Conflict, "Die Lücke ist bereits geschlossen")
            else -> call.respond(result)
        }
    }
    get("/overview") {
        val current = currentMonth(clock)
        val month = when (val raw = call.request.queryParameters["month"]) {
            null -> current
            else -> runCatching { YearMonth.parse(raw) }.getOrNull() ?: return@get call.respondError(HttpStatusCode.BadRequest, "Ungültiger Monat")
        }
        call.respond(
            transaction(db) {
                val balances = Accounts.selectAll().orderBy(Accounts.id).map { currentBalance(it) }
                OverviewDto(balances = balances, openGaps = gaps(GapState.OPEN), spending = spendingFor(month, current))
            },
        )
    }
}
