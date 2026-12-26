package kontor.core

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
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
 * are left out.
 */
internal fun netSpending(
    month: YearMonth,
    currentMonth: YearMonth,
    signedCentsByCategory: List<Pair<Long?, Long>>,
    categoryNames: Map<Long, String>,
): Spending {
    val categories = signedCentsByCategory
        .groupBy({ it.first?.takeIf(categoryNames::containsKey) }, { it.second })
        .mapNotNull { (categoryId, amounts) ->
            val net = amounts.sum()
            if (net == 0L) null else CategorySpending(categoryId, categoryId?.let(categoryNames::getValue) ?: UNCATEGORIZED_LABEL, net)
        }
        .sortedWith(
            compareByDescending<CategorySpending> { abs(it.netCents) }
                .thenByDescending { it.netCents }
                .thenBy { it.name },
        )
    val incomeCents = categories.filter { it.netCents > 0 }.sumOf { it.netCents }
    val expenseCents = categories.filter { it.netCents < 0 }.sumOf { -it.netCents }
    return Spending(
        month = month,
        currentMonth = currentMonth,
        netCents = incomeCents - expenseCents,
        incomeCents = incomeCents,
        expenseCents = expenseCents,
        categories = categories,
    )
}

internal fun SqlSession.spendingFor(month: YearMonth, current: YearMonth): Spending {
    val from = LocalDate(month.year, month.month, 1)
    val next = month.plus(1, DateTimeUnit.MONTH)
    val until = LocalDate(next.year, next.month, 1)
    val rows = query(
        "SELECT category_id, amount_cents FROM transaction_ WHERE date >= ? AND date < ?",
        from.toString(),
        until.toString(),
    ) { it.getLongOrNull(0) to it.getLong(1) }
    val names = query("SELECT id, name FROM category") { it.getLong(0) to it.getString(1) }.toMap()
    return netSpending(month, current, rows, names)
}
