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
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * One Balance in an Account's sequence. [booked] is the sum of the Transactions Extraction read from that email, as
 * stored with the Balance (not the live rows, which the owner may have deleted). [before] is therefore the exact
 * Balance immediately before this email's Transactions were booked.
 */
internal data class BalanceStep(
    val emailId: Long,
    val receivedAt: Instant,
    val date: LocalDate,
    val balance: Long,
    val booked: Long,
) {
    val before: Long get() = balance - booked
}

/**
 * Maximum delay across a Gap boundary for which an earlier chain may still end after a later chain starts.
 * Larger overlaps indicate a coincidental balance match across unrelated Gaps rather than an out-of-order email.
 */
private val MAX_GAP_REORDER_WINDOW = 7.days

/**
 * Reconstructs an Account's ledger order from its Balance snapshots.
 *
 * Emails can arrive out of order (SMTP delays, same-second batch notifications, late deliveries with a newer
 * `receivedAt`). Every email reports both its resulting Balance ([BalanceStep.balance]) and the sum of its booked
 * Transactions ([BalanceStep.booked]), so it defines an exact balance transition `before -> balance`.
 *
 * 1. When arrival order `(receivedAt, emailId)` already chains cleanly, keep it as-is.
 * 2. Otherwise, pair incoming transitions (`u.balance == B`) with outgoing transitions (`v.before == B`) at each
 *    balance value `B` by closest arrival time (preferring in-order pairs), extract maximal trails and closed cycles,
 *    and splice cycles into trails at the temporally closest matching balance vertex.
 * 3. Order the resulting trails chronologically. If a multi-trail result has an earlier trail reaching far past a
 *    later trail (coincidental balance match across unrelated Gaps), split the earlier trail at the crossing point so
 *    newer balances stay at the end.
 */
internal fun orderBalanceSteps(rawSteps: List<BalanceStep>): List<BalanceStep> {
    val steps = rawSteps.sortedWith(compareBy({ it.receivedAt }, { it.emailId }))
    val n = steps.size
    if (n <= 1) return steps
    if ((1 until n).all { steps[it - 1].balance == steps[it].before }) return steps

    val next = IntArray(n) { -1 }
    val prev = IntArray(n) { -1 }

    val insByBalance = HashMap<Long, MutableList<Int>>()
    val outsByBalance = HashMap<Long, MutableList<Int>>()
    for (i in 0 until n) {
        insByBalance.getOrPut(steps[i].balance) { mutableListOf() }.add(i)
        outsByBalance.getOrPut(steps[i].before) { mutableListOf() }.add(i)
    }

    data class PairCandidate(val u: Int, val v: Int, val timeDistMs: Long, val outOfOrder: Int, val rankDist: Int)

    for ((balance, ins) in insByBalance) {
        val outs = outsByBalance[balance] ?: continue
        val candidates = ArrayList<PairCandidate>(ins.size * outs.size)
        for (u in ins) {
            val uMs = steps[u].receivedAt.toEpochMilliseconds()
            for (v in outs) {
                if (u == v) continue
                val vMs = steps[v].receivedAt.toEpochMilliseconds()
                candidates.add(PairCandidate(u, v, abs(vMs - uMs), if (v > u) 0 else 1, abs(v - u)))
            }
        }
        candidates.sortWith(compareBy({ it.timeDistMs }, { it.outOfOrder }, { it.rankDist }, { it.u }, { it.v }))
        for (c in candidates) {
            if (next[c.u] == -1 && prev[c.v] == -1) {
                next[c.u] = c.v
                prev[c.v] = c.u
            }
        }
    }

    val visited = BooleanArray(n)
    val trails = mutableListOf<MutableList<Int>>()
    val cycles = mutableListOf<List<Int>>()

    for (i in 0 until n) {
        if (prev[i] != -1) continue
        if (next[i] == -1 && steps[i].before == steps[i].balance) {
            // Self-loop (email whose lines net to zero) left unmatched: treat as a 1-edge cycle so it can be spliced.
            visited[i] = true
            cycles.add(listOf(i))
            continue
        }
        val trail = mutableListOf<Int>()
        var cur = i
        while (cur != -1 && !visited[cur]) {
            visited[cur] = true
            trail.add(cur)
            cur = next[cur]
        }
        trails.add(trail)
    }

    for (i in 0 until n) {
        if (visited[i]) continue
        val cycle = mutableListOf<Int>()
        var cur = i
        while (!visited[cur]) {
            visited[cur] = true
            cycle.add(cur)
            cur = next[cur]
        }
        cycles.add(cycle)
    }

    fun rotateToEarliest(cycle: List<Int>): MutableList<Int> {
        val start = cycle.indices.minBy { cycle[it] }
        return (cycle.drop(start) + cycle.take(start)).toMutableList()
    }

    // Splice every closed cycle into a trail that visits one of its balance vertices.
    while (cycles.isNotEmpty()) {
        var spliced = false
        val iter = cycles.iterator()
        while (iter.hasNext()) {
            val cycle = iter.next()
            val cycleTimeMs = cycle.minOf { steps[it].receivedAt.toEpochMilliseconds() }
            var bestTrailIdx = -1
            var bestPos = -1
            var bestRot = -1
            var bestDist = Long.MAX_VALUE

            for (tIdx in trails.indices) {
                val trail = trails[tIdx]
                for (pos in 0..trail.size) {
                    val vertexBalance = if (pos == 0) steps[trail[0]].before else steps[trail[pos - 1]].balance
                    val refMs = when (pos) {
                        0 -> steps[trail[0]].receivedAt.toEpochMilliseconds()
                        trail.size -> steps[trail.last()].receivedAt.toEpochMilliseconds()
                        else -> (steps[trail[pos - 1]].receivedAt.toEpochMilliseconds() + steps[trail[pos]].receivedAt.toEpochMilliseconds()) / 2
                    }
                    val dist = abs(refMs - cycleTimeMs)
                    if (dist >= bestDist) continue
                    val rot = cycle.indexOfFirst { steps[it].before == vertexBalance }
                    if (rot >= 0) {
                        bestDist = dist
                        bestTrailIdx = tIdx
                        bestPos = pos
                        bestRot = rot
                    }
                }
            }

            if (bestTrailIdx >= 0) {
                val rotated = cycle.drop(bestRot) + cycle.take(bestRot)
                trails[bestTrailIdx].addAll(bestPos, rotated)
                iter.remove()
                spliced = true
            }
        }
        if (!spliced) {
            // Standalone cycle(s) sharing no vertex with any open trail: promote the earliest one and try splicing again.
            val earliestIdx = cycles.indices.minBy { idx -> cycles[idx].min() }
            trails.add(rotateToEarliest(cycles.removeAt(earliestIdx)))
        }
    }

    fun sortTrails() {
        trails.sortWith(compareBy({ trail -> trail.minOf { steps[it].receivedAt } }, { trail -> trail.min() }))
    }

    sortTrails()
    if (trails.size > 1) {
        while (true) {
            var splitDone = false
            for (i in 0 until trails.lastIndex) {
                val current = trails[i]
                if (current.size < 2) continue
                val nextFirstTime = steps[trails[i + 1].first()].receivedAt
                if (steps[current.last()].receivedAt - nextFirstTime > MAX_GAP_REORDER_WINDOW) {
                    val minPos = current.indices.minBy { steps[current[it]].receivedAt }
                    val splitAt = ((minPos + 1) until current.size).firstOrNull { steps[current[it]].receivedAt > nextFirstTime }
                    if (splitAt != null) {
                        val left = current.subList(0, splitAt).toMutableList()
                        val right = current.subList(splitAt, current.size).toMutableList()
                        trails[i] = left
                        trails.add(i + 1, right)
                        sortTrails()
                        splitDone = true
                        break
                    }
                }
            }
            if (!splitDone) break
        }
    }

    return trails.flatMap { trail -> trail.map { steps[it] } }
}

/** The Account's Balances in reconstructed ledger order (see [orderBalanceSteps]). */
private fun JdbcTransaction.sequence(accountId: Long): List<BalanceStep> =
    orderBalanceSteps(
        BalanceSnapshots.innerJoin(ProcessedEmails).select(BalanceSnapshots.columns + ProcessedEmails.receivedAt)
            .where { BalanceSnapshots.accountId eq accountId }
            .map {
                BalanceStep(
                    it[BalanceSnapshots.emailId], Instant.parse(it[ProcessedEmails.receivedAt]), LocalDate.parse(it[BalanceSnapshots.date]),
                    it[BalanceSnapshots.cents], it[BalanceSnapshots.bookedCents] ?: 0L,
                )
            },
    )

/**
 * Monotonic upper arrival bound for each step in [steps]: if step `i` was reordered before a later step `j` that
 * arrived earlier, `i` actually occurred no later than `j`. Because the result is non-decreasing and Review emails have
 * distinct IDs from Balance emails, the intervals between consecutive steps partition Review bookings without overlap.
 */
private fun effectiveOrders(steps: List<BalanceStep>): List<EmailOrder> {
    if (steps.isEmpty()) return emptyList()
    val result = arrayOfNulls<EmailOrder>(steps.size)
    var minOrder = emailOrderOf(steps.last())
    result[steps.lastIndex] = minOrder
    for (i in steps.lastIndex - 1 downTo 0) {
        val order = emailOrderOf(steps[i])
        if (order < minOrder) minOrder = order
        result[i] = minOrder
    }
    return result.map { it!! }
}

/**
 * Reconciles every `OPEN` Gap on [accountId] against its reconstructed Balance sequence.
 *
 * - The first step of an Account only sets the starting Balance and cannot have an `OPEN` Gap.
 * - For every subsequent step, previous Balance + this email's booked Transactions + Review Transactions in between
 *   must equal this email's Balance.
 * - `FILLED` and `ACKNOWLEDGED` Gaps are owner decisions and stay untouched.
 * - An existing `OPEN` Gap whose range and missing amount are unchanged is kept in place (preserving its id).
 */
internal fun JdbcTransaction.reconcileGaps(accountId: Long, now: Instant) {
    val steps = sequence(accountId)
    if (steps.isEmpty()) return
    val orders = effectiveOrders(steps)
    val reviews = bookedInReview(accountId)
    val existingByEmail = Gaps.selectAll().where { Gaps.accountId eq accountId }.associateBy { it[Gaps.emailId] }

    val firstExisting = existingByEmail[steps.first().emailId]
    if (firstExisting != null && firstExisting[Gaps.state] == GapState.OPEN.name) {
        Gaps.deleteWhere { Gaps.id eq firstExisting[Gaps.id] }
    }

    for (i in 1 until steps.size) {
        val previous = steps[i - 1]
        val step = steps[i]
        val existing = existingByEmail[step.emailId]
        if (existing != null && existing[Gaps.state] != GapState.OPEN.name) continue

        val reviewCents = reviews.filter { it.order > orders[i - 1] && it.order < orders[i] }.sumOf { it.cents }
        val missing = step.balance - (previous.balance + step.booked + reviewCents)
        if (missing == 0L) {
            if (existing != null) Gaps.deleteWhere { Gaps.id eq existing[Gaps.id] }
            continue
        }

        val from = minOf(previous.date, step.date).toString()
        val to = maxOf(previous.date, step.date).toString()
        if (existing != null && existing[Gaps.fromDate] == from && existing[Gaps.toDate] == to && existing[Gaps.missingCents] == missing) {
            continue
        }
        if (existing != null) Gaps.deleteWhere { Gaps.id eq existing[Gaps.id] }
        Gaps.insert {
            it[Gaps.accountId] = accountId
            it[fromDate] = from
            it[toDate] = to
            it[missingCents] = missing
            it[state] = GapState.OPEN.name
            it[Gaps.emailId] = step.emailId
            it[createdAt] = now.toString()
        }
    }
}

/**
 * The Gap check after [emailId]'s Balance was recorded: re-reconciles the Account's sequence so an email arriving out
 * of order slots into its true place in the balance chain and clears any false `OPEN` Gaps it caused or resolved.
 */
internal fun JdbcTransaction.checkGaps(accountId: Long, @Suppress("UNUSED_PARAMETER") emailId: Long, now: Instant) {
    reconcileGaps(accountId, now)
}

/**
 * The email [emailId], which recorded no Balance, was resolved in Review into Transactions on [accountId]. They change
 * what the next Balance on that Account is checked against, so the Account's `OPEN` Gaps are reconciled.
 */
internal fun JdbcTransaction.recheckAfterReview(accountId: Long, @Suppress("UNUSED_PARAMETER") emailId: Long, now: Instant) {
    reconcileGaps(accountId, now)
}

/** An email's place in received order (ties broken by recording order). */
private data class EmailOrder(val receivedAt: Instant, val emailId: Long) : Comparable<EmailOrder> {
    override fun compareTo(other: EmailOrder) = compareValuesBy(this, other, { it.receivedAt }, { it.emailId })
}

private fun emailOrderOf(step: BalanceStep) = EmailOrder(step.receivedAt, step.emailId)

/** One Transaction on an Account that the owner entered in Review, with its email's place in received order. */
private class ReviewBooking(val order: EmailOrder, val cents: Long)

/** The Transactions on [accountId] entered in Review for emails that recorded no Balance. */
private fun JdbcTransaction.bookedInReview(accountId: Long): List<ReviewBooking> =
    Transactions.join(ProcessedEmails, JoinType.INNER, Transactions.emailId, ProcessedEmails.id)
        .select(Transactions.amountCents, ProcessedEmails.id, ProcessedEmails.receivedAt)
        .where { (Transactions.accountId eq accountId) and (ProcessedEmails.id notInSubQuery BalanceSnapshots.select(BalanceSnapshots.emailId)) }
        .map { ReviewBooking(EmailOrder(Instant.parse(it[ProcessedEmails.receivedAt]), it[ProcessedEmails.id]), it[Transactions.amountCents]) }

/**
 * The Account's current Balance: the latest one in the reconstructed balance sequence, plus the Transactions entered in
 * Review for emails received after it (the bank's next Balance will include them). It is then as of the latest such
 * email. Null while no email has reported a Balance.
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
