package kontor.server

import kontor.shared.CategorySpendingDto
import kontor.shared.SpendingDto
import kontor.shared.UNCATEGORIZED_LABEL
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.math.abs
import kotlin.time.Clock

/** The month containing [clock]'s now, in Berlin time. */
internal fun currentMonth(clock: Clock): YearMonth {
    val today = clock.now().toLocalDateTime(KONTOR_ZONE).date
    return YearMonth(today.year, today.month)
}

/**
 * The month's balance (Einnahmen + Ausgaben). Every Transaction of the month on every Account counts (Bargeld
 * included, no transfer handling), grouped by Category, with Transactions without a Category in one "Ohne Kategorie"
 * bucket. Each group's signed net is the sum of its incoming and outgoing Transactions; only groups that net to zero
 * are left out. [SpendingDto.incomeCents] sums positive-net groups, [SpendingDto.expenseCents] sums negative-net groups
 * as a positive magnitude, and [SpendingDto.netCents] equals `incomeCents - expenseCents` (the exact net total of the
 * month's Transactions).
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
        .groupBy({ it.first?.takeIf(categoryNames::containsKey) }, { it.second })
        .mapNotNull { (categoryId, amounts) ->
            val net = amounts.sum()
            if (net == 0L) null else CategorySpendingDto(categoryId, categoryId?.let(categoryNames::getValue) ?: UNCATEGORIZED_LABEL, net)
        }
        .sortedWith(
            compareByDescending<CategorySpendingDto> { abs(it.netCents) }
                .thenByDescending { it.netCents }
                .thenBy { it.name },
        )
    val incomeCents = categories.filter { it.netCents > 0 }.sumOf { it.netCents }
    val expenseCents = categories.filter { it.netCents < 0 }.sumOf { -it.netCents }
    return SpendingDto(
        month = month,
        currentMonth = currentMonth,
        netCents = incomeCents - expenseCents,
        incomeCents = incomeCents,
        expenseCents = expenseCents,
        categories = categories,
    )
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
