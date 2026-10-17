package kontor.shared

import kotlinx.datetime.YearMonth
import kotlinx.serialization.Serializable

/** The name of the bucket that collects spending without a Category. */
const val UNCATEGORIZED_LABEL = "Ohne Kategorie"

/**
 * One bar of the Kategorie chart. [spentCents] is the Category's net spending for the month: its outgoing
 * Transactions minus its incoming ones (Erstattungen), always greater than 0 (a Category that nets to zero or
 * below is left out). [categoryId] is null for the bucket of Transactions without a Category, which counts only
 * outgoing Transactions.
 */
@Serializable
data class CategorySpendingDto(
    val categoryId: Long? = null,
    val name: String,
    val spentCents: Long,
)

/**
 * The month's spending (`GET /api/overview?month=2026-10`). [totalCents] is exactly the sum of [categories], so the
 * chart always adds up to the shown total. [categories] is sorted from most to least spent.
 * [currentMonth] is the server's current month (Berlin time), so the app knows where "next" ends.
 */
@Serializable
data class SpendingDto(
    val month: YearMonth,
    val currentMonth: YearMonth,
    val totalCents: Long = 0,
    val categories: List<CategorySpendingDto> = emptyList(),
)
