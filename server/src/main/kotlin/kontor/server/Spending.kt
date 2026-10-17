package kontor.server

import kontor.shared.CategorySpendingDto
import kontor.shared.SpendingDto
import kontor.shared.UNCATEGORIZED_LABEL
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.time.Clock

/** The month containing [clock]'s now, in Berlin time. */
internal fun currentMonth(clock: Clock): YearMonth {
    val today = clock.now().toLocalDateTime(KONTOR_ZONE).date
    return YearMonth(today.year, today.month)
}

/**
 * The month's spending. Every Transaction of the month on every Account counts (Bargeld included, no transfer
 * handling), grouped by Category, with Transactions without a Category in one "Ohne Kategorie" bucket. Per Category,
 * net spending is outgoing minus incoming (Erstattungen); the "Ohne Kategorie" bucket counts only outgoing ones, as
 * uncategorized income must never offset spending. A group that nets to zero or below is not spending and
 * is left out (a surplus refund never reduces another Category). The total is the sum of the kept groups, so the
 * chart adds up to it, and incoming Transactions in a Category such as Einkommen simply net below zero.
 * A Transaction belongs to the month of its own date, so a refund in a later month nets there, not against the purchase.
 *
 * @param signedCentsByCategory the month's Transactions as (categoryId or null, signed cents).
 */
internal fun netSpending(
    month: YearMonth,
    currentMonth: YearMonth,
    signedCentsByCategory: List<Pair<Long?, Long>>,
    categoryNames: Map<Long, String>,
): SpendingDto {
    val categories = signedCentsByCategory
        // A categoryId without a Category row cannot happen (deleting a Category clears it); it would count as uncategorized.
        .groupBy({ it.first?.takeIf(categoryNames::containsKey) }, { -it.second })
        .mapNotNull { (categoryId, nets) ->
            // Without a Category an incoming Transaction is not known to be a refund (it may be a salary awaiting a
            // Vorschlag), so the bucket counts only what left the Account.
            val spent = if (categoryId == null) nets.filter { it > 0 }.sum() else nets.sum()
            if (spent <= 0) null else CategorySpendingDto(categoryId, categoryId?.let(categoryNames::getValue) ?: UNCATEGORIZED_LABEL, spent)
        }
        .sortedWith(compareByDescending<CategorySpendingDto> { it.spentCents }.thenBy { it.name })
    return SpendingDto(month, currentMonth, categories.sumOf { it.spentCents }, categories)
}

internal fun JdbcTransaction.spendingFor(month: YearMonth, current: YearMonth): SpendingDto {
    val from = LocalDate(month.year, month.month, 1)
    val next = month.plus(1, DateTimeUnit.MONTH)
    val until = LocalDate(next.year, next.month, 1)
    // Dates are stored as ISO text, which sorts chronologically.
    val rows = Transactions.selectAll()
        .where { (Transactions.date greaterEq from.toString()) and (Transactions.date less until.toString()) }
        .map { it[Transactions.categoryId] to it[Transactions.amountCents] }
    val names = Categories.selectAll().associate { it[Categories.id] to it[Categories.name] }
    return netSpending(month, current, rows, names)
}
