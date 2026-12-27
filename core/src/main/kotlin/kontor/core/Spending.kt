package kontor.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.time.Clock

private const val SETTING_OVERVIEW_FROM = "overview_custom_from"
private const val SETTING_OVERVIEW_TO = "overview_custom_to"

/** The month containing [clock]'s now, in Berlin time. */
internal fun currentMonth(clock: Clock): YearMonth {
    val today = clock.now().toLocalDateTime(KONTOR_ZONE).date
    return YearMonth(today.year, today.month)
}

/**
 * The period's balance (Einnahmen + Ausgaben). Every Transaction in [period] (inclusive) on every Account counts
 * (Bargeld included, no transfer handling), grouped by Category, with Transactions without a Category in one
 * "Ohne Kategorie" bucket. Each group's signed net is the sum of its incoming and outgoing Transactions; only groups
 * that net to zero are left out.
 */
internal fun netSpending(
    period: SpendingPeriod,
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
        period = period,
        currentMonth = currentMonth,
        netCents = incomeCents - expenseCents,
        incomeCents = incomeCents,
        expenseCents = expenseCents,
        categories = categories,
    )
}

internal fun SqlSession.spendingFor(period: SpendingPeriod, current: YearMonth): Spending {
    val rows = query(
        "SELECT category_id, amount_cents FROM transaction_ WHERE date >= ? AND date <= ?",
        period.from.toString(),
        period.to.toString(),
    ) { it.getLongOrNull(0) to it.getLong(1) }
    val names = query("SELECT id, name FROM category") { it.getLong(0) to it.getString(1) }.toMap()
    return netSpending(period, current, rows, names)
}

internal fun SqlSession.loadSavedOverviewRange(): SpendingPeriod.CustomRange? {
    val settings = query(
        "SELECT key, value FROM app_setting WHERE key IN (?, ?)",
        SETTING_OVERVIEW_FROM,
        SETTING_OVERVIEW_TO,
    ) { it.getString(0) to it.getString(1) }.toMap()
    val from = settings[SETTING_OVERVIEW_FROM]?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
    val to = settings[SETTING_OVERVIEW_TO]?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
    if (from > to) return null
    return SpendingPeriod.CustomRange(from, to)
}

internal fun SqlSession.storeOverviewRange(from: LocalDate, to: LocalDate) {
    exec("INSERT OR REPLACE INTO app_setting (key, value) VALUES (?, ?)", SETTING_OVERVIEW_FROM, from.toString())
    exec("INSERT OR REPLACE INTO app_setting (key, value) VALUES (?, ?)", SETTING_OVERVIEW_TO, to.toString())
}

internal fun SqlSession.deleteOverviewRange() {
    update("DELETE FROM app_setting WHERE key IN (?, ?)", SETTING_OVERVIEW_FROM, SETTING_OVERVIEW_TO)
}
