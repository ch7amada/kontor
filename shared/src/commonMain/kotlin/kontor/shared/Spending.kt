package kontor.shared

import kotlinx.datetime.YearMonth
import kotlinx.serialization.Serializable

/** The name of the bucket that collects Transactions without a Category. */
const val UNCATEGORIZED_LABEL = "Ohne Kategorie"

/**
 * One bar of the Kategorie chart. [netCents] is the Category's signed net total for the month (sum of all its
 * Transactions, incoming minus outgoing): positive for net income, negative for net spending, never 0 (a Category that
 * nets to zero is left out). [categoryId] is null for the bucket of Transactions without a Category.
 */
@Serializable
data class CategorySpendingDto(
    val categoryId: Long? = null,
    val name: String,
    val netCents: Long,
)

/**
 * The month's overview (`GET /api/overview?month=2026-10`): signed net total, net Einnahmen and net Ausgaben across
 * categories, and one entry per non-zero Category. [incomeCents] is the sum of positive-net [categories],
 * [expenseCents] is the positive magnitude of negative-net [categories], and [netCents] equals
 * `incomeCents - expenseCents` (and `categories.sumOf { it.netCents }`).
 * [categories] is sorted from largest magnitude to smallest (ties: income before spending, then name).
 * [currentMonth] is the server's current month (Berlin time), so the app knows where "next" ends.
 */
@Serializable
data class SpendingDto(
    val month: YearMonth,
    val currentMonth: YearMonth,
    val netCents: Long = 0,
    val incomeCents: Long = 0,
    val expenseCents: Long = 0,
    val categories: List<CategorySpendingDto> = emptyList(),
)
