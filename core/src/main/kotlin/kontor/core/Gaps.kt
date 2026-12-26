package kontor.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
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

private val MAX_GAP_REORDER_WINDOW = 7.days

/**
 * Reconstructs an Account's ledger order from its Balance snapshots.
 *
 * Emails can arrive out of order (SMTP delays, same-second batch notifications, late deliveries with a newer
 * `receivedAt`). Every email reports both its resulting Balance ([BalanceStep.balance]) and the sum of its booked
 * Transactions ([BalanceStep.booked]), so it defines an exact balance transition `before -> balance`.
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

private fun SqlSession.sequence(accountId: Long): List<BalanceStep> =
    orderBalanceSteps(
        query(
            "SELECT bs.email_id, pe.received_at, bs.date, bs.cents, bs.booked_cents " +
                "FROM balance_snapshot bs INNER JOIN processed_email pe ON bs.email_id = pe.id " +
                "WHERE bs.account_id = ?",
            accountId,
        ) { row ->
            BalanceStep(
                emailId = row.getLong(0),
                receivedAt = Instant.parse(row.getString(1)),
                date = LocalDate.parse(row.getString(2)),
                balance = row.getLong(3),
                booked = row.getLongOrNull(4) ?: 0L,
            )
        },
    )

private data class EmailOrder(val receivedAt: Instant, val emailId: Long) : Comparable<EmailOrder> {
    override fun compareTo(other: EmailOrder) = compareValuesBy(this, other, { it.receivedAt }, { it.emailId })
}

private fun emailOrderOf(step: BalanceStep) = EmailOrder(step.receivedAt, step.emailId)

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

private class ExistingGap(
    val id: Long,
    val emailId: Long,
    val fromDate: String,
    val toDate: String,
    val missingCents: Long,
    val state: String,
)

/**
 * Reconciles every `OPEN` Gap on [accountId] against its reconstructed Balance sequence.
 */
internal fun SqlSession.reconcileGaps(accountId: Long, now: Instant) {
    val steps = sequence(accountId)
    if (steps.isEmpty()) return
    val orders = effectiveOrders(steps)
    val reviews = bookedInReview(accountId)
    val existingByEmail = query(
        "SELECT id, email_id, from_date, to_date, missing_cents, state FROM gap WHERE account_id = ?",
        accountId,
    ) { r -> ExistingGap(r.getLong(0), r.getLong(1), r.getString(2), r.getString(3), r.getLong(4), r.getString(5)) }
        .associateBy { it.emailId }

    val firstExisting = existingByEmail[steps.first().emailId]
    if (firstExisting != null && firstExisting.state == GapState.OPEN.name) {
        update("DELETE FROM gap WHERE id = ?", firstExisting.id)
    }

    for (i in 1 until steps.size) {
        val previous = steps[i - 1]
        val step = steps[i]
        val existing = existingByEmail[step.emailId]
        if (existing != null && existing.state != GapState.OPEN.name) continue

        val reviewCents = reviews.filter { it.order > orders[i - 1] && it.order < orders[i] }.sumOf { it.cents }
        val missing = step.balance - (previous.balance + step.booked + reviewCents)
        if (missing == 0L) {
            if (existing != null) update("DELETE FROM gap WHERE id = ?", existing.id)
            continue
        }

        val from = minOf(previous.date, step.date).toString()
        val to = maxOf(previous.date, step.date).toString()
        if (existing != null && existing.fromDate == from && existing.toDate == to && existing.missingCents == missing) {
            continue
        }
        if (existing != null) update("DELETE FROM gap WHERE id = ?", existing.id)
        insert(
            "INSERT INTO gap (account_id, from_date, to_date, missing_cents, state, email_id, created_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            accountId,
            from,
            to,
            missing,
            GapState.OPEN.name,
            step.emailId,
            now.toString(),
        )
    }
}

private class ReviewBooking(val order: EmailOrder, val cents: Long)

private fun SqlSession.bookedInReview(accountId: Long): List<ReviewBooking> =
    query(
        "SELECT t.amount_cents, pe.id, pe.received_at " +
            "FROM transaction_ t INNER JOIN processed_email pe ON t.email_id = pe.id " +
            "WHERE t.account_id = ? AND pe.id NOT IN (SELECT email_id FROM balance_snapshot)",
        accountId,
    ) { r -> ReviewBooking(EmailOrder(Instant.parse(r.getString(2)), r.getLong(1)), r.getLong(0)) }

internal fun SqlSession.currentBalance(account: Account): AccountBalance {
    val latest = sequence(account.id).lastOrNull()
    val later = latest?.let { step -> bookedInReview(account.id).filter { it.order > emailOrderOf(step) } }.orEmpty()
    val asOf = (listOfNotNull(latest?.date) + later.map { it.order.receivedAt.toLocalDateTime(KONTOR_ZONE).date }).maxOrNull()
    return AccountBalance(account.id, account.name, latest?.balance?.plus(later.sumOf { it.cents }), asOf, account.kind)
}

internal fun SqlSession.fillGapFor(accountId: Long, signedCents: Long, transactionId: Long, now: Instant) {
    val gapId = query(
        "SELECT id FROM gap WHERE account_id = ? AND state = ? AND missing_cents = ? ORDER BY to_date ASC, id ASC LIMIT 1",
        accountId,
        GapState.OPEN.name,
        signedCents,
    ) { it.getLong(0) }.singleOrNull() ?: return
    update(
        "UPDATE gap SET state = ?, resolved_at = ?, filling_transaction_id = ? WHERE id = ?",
        GapState.FILLED.name,
        now.toString(),
        transactionId,
        gapId,
    )
}

internal fun SqlSession.reopenGapsFilledBy(transactionId: Long) {
    update(
        "UPDATE gap SET state = ?, resolved_at = NULL, filling_transaction_id = NULL WHERE filling_transaction_id = ?",
        GapState.OPEN.name,
        transactionId,
    )
}

internal fun SqlRow.toGap() = Gap(
    id = getLong(0),
    accountId = getLong(1),
    fromDate = LocalDate.parse(getString(2)),
    toDate = LocalDate.parse(getString(3)),
    missingCents = getLong(4),
    state = GapState.valueOf(getString(5)),
    createdAt = Instant.parse(getString(6)),
    resolvedAt = getStringOrNull(7)?.let(Instant::parse),
)

internal const val GAP_COLUMNS = "id, account_id, from_date, to_date, missing_cents, state, created_at, resolved_at"

internal fun SqlSession.listGaps(state: GapState? = null): List<Gap> =
    if (state == null) {
        query("SELECT $GAP_COLUMNS FROM gap ORDER BY to_date ASC, id ASC") { it.toGap() }
    } else {
        query("SELECT $GAP_COLUMNS FROM gap WHERE state = ? ORDER BY to_date ASC, id ASC", state.name) { it.toGap() }
    }
