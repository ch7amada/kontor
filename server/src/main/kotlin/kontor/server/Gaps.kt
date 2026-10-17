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
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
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
 * The Gap check for the email whose Balance was just recorded: previous Balance + this email's Transactions must
 * equal this email's Balance. The previous Balance is the one of the latest email received before it, so an email
 * a Pull delivers late is slotted into its place in received order, not treated as the newest.
 *
 * - The first email of an Account only sets the starting Balance: no check.
 * - A late email also changes what its successor is checked against. The successor's Gap is therefore re-decided:
 *   an `OPEN` one is dropped and re-computed (it may have been caused by this very email being absent); a filled or
 *   acknowledged one is the owner's decision and stays as it is.
 *
 * A Gap is recorded at most once per email (unique email id) and covers the dates from the previous Balance's
 * date to this email's date.
 */
internal fun JdbcTransaction.checkGaps(accountId: Long, emailId: Long, now: Instant) {
    val steps = sequence(accountId)
    val index = steps.indexOfFirst { it.emailId == emailId }
    check(index >= 0)
    checkStep(steps.getOrNull(index - 1), steps[index], now)
    steps.getOrNull(index + 1)?.let { successor ->
        val existing = Gaps.selectAll().where { Gaps.emailId eq successor.emailId }.singleOrNull()
        if (existing == null || existing[Gaps.state] == GapState.OPEN.name) {
            Gaps.deleteWhere { Gaps.emailId eq successor.emailId }
            checkStep(steps[index], successor, now)
        }
    }
}

private fun JdbcTransaction.checkStep(previous: BalanceStep?, step: BalanceStep, now: Instant) {
    if (previous == null) return
    val missing = step.balance - (previous.balance + step.booked)
    if (missing == 0L) return
    if (!Gaps.selectAll().where { Gaps.emailId eq step.emailId }.empty()) return
    val accountId = BalanceSnapshots.selectAll().where { BalanceSnapshots.emailId eq step.emailId }.single()[BalanceSnapshots.accountId]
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

/**
 * A manual Transaction of exactly the missing amount on the Gap's Account fills the oldest such open Gap.
 * Only manual Transactions are offered here (the caller), as imported ones are the bank's own bookings.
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
        val id = call.parameters["id"]?.toLongOrNull() ?: return@post call.respondError(HttpStatusCode.NotFound, "Lücke nicht gefunden")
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
                val balances = Accounts.selectAll().orderBy(Accounts.id).map { account ->
                    val latest = sequence(account[Accounts.id]).lastOrNull()
                    AccountBalanceDto(account[Accounts.id], account[Accounts.name], latest?.balance, latest?.date)
                }
                OverviewDto(balances = balances, openGaps = gaps(GapState.OPEN), spending = spendingFor(month, current))
            },
        )
    }
}
