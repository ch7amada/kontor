package kontor.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class SpendingTest {
    private val october = YearMonth(2026, 10)
    private fun clock() = TestClock(Instant.parse("2026-10-17T10:00:00Z"))

    private fun TestKontor.accountId(name: String) = service.accounts().single { it.name == name }.id
    private fun TestKontor.categoryId(name: String) = service.categories().single { it.name == name }.id

    private var nextMerchant = 0

    private fun TestKontor.add(
        date: String,
        cents: Long,
        direction: Direction = Direction.OUT,
        account: String = "Giro",
        category: String? = null,
        merchant: String = "Händler ${++nextMerchant}",
    ) {
        val created = service.createTransaction(
            CreateTransactionRequest(accountId(account), LocalDate.parse(date), cents, direction, merchant),
        )
        if (category != null) {
            service.updateTransaction(created.id, UpdateTransactionRequest(categoryId = categoryId(category)))
        }
    }

    private fun TestKontor.spending(month: YearMonth? = null): Spending = assertNotNull(service.overview(month).spending)

    @Test
    fun theMonthTotalCountsEveryOutgoingTransactionAcrossAccountsIncludingBargeld() = kontorTest(clock()) {
        add("2026-10-03", 2_000, account = "Giro", category = "Lebensmittel")
        add("2026-10-17", 550, account = "Bargeld", category = "Restaurant")
        add("2026-10-09", 1_250, account = "Giro")

        val spending = spending()

        assertEquals(october, spending.month)
        assertEquals(-3_800L, spending.netCents)
        assertEquals(0L, spending.incomeCents)
        assertEquals(3_800L, spending.expenseCents)
    }

    @Test
    fun onlyTransactionsOfTheRequestedMonthCount() = kontorTest(clock()) {
        add("2026-09-30", 7_000, category = "Lebensmittel")
        add("2026-10-01", 1_000, category = "Lebensmittel")
        add("2026-10-31", 2_000, category = "Lebensmittel")
        add("2026-11-01", 4_000, category = "Lebensmittel")

        assertEquals(-3_000L, spending().netCents)
        assertEquals(-7_000L, spending(YearMonth(2026, 9)).netCents)
        assertEquals(-4_000L, spending(YearMonth(2026, 11)).netCents)
        assertEquals(0L, spending(YearMonth(2026, 8)).netCents)
        assertEquals(YearMonth(2026, 9), spending(YearMonth(2026, 9)).month)
    }

    @Test
    fun theDefaultMonthIsTheCurrentMonthInBerlinTime() = kontorTest(TestClock(Instant.parse("2026-09-30T22:30:00Z"))) {
        add("2026-10-01", 1_000)

        val spending = spending()

        assertEquals(october, spending.month)
        assertEquals(october, spending.currentMonth)
        assertEquals(-1_000L, spending.netCents)
    }

    @Test
    fun anEarlierMonthStillReportsTheCurrentMonth() = kontorTest(clock()) {
        assertEquals(october, spending(YearMonth(2026, 3)).currentMonth)
    }

    @Test
    fun aRefundIsNettedOutOfItsCategory() = kontorTest(clock()) {
        add("2026-10-02", 10_000, category = "Shopping", merchant = "Zalando")
        add("2026-10-12", 2_500, Direction.IN, category = "Shopping", merchant = "Zalando")
        add("2026-10-05", 3_000, category = "Lebensmittel")

        val spending = spending()

        assertEquals(
            listOf(
                CategorySpending(categoryId("Shopping"), "Shopping", -7_500),
                CategorySpending(categoryId("Lebensmittel"), "Lebensmittel", -3_000),
            ),
            spending.categories,
        )
        assertEquals(-10_500L, spending.netCents)
        assertEquals(0L, spending.incomeCents)
        assertEquals(10_500L, spending.expenseCents)
    }

    @Test
    fun aCategoryWhoseIncomeExceedsItsSpendingShowsAsPositiveNetAndContributesToIncomeAndTotal() = kontorTest(clock()) {
        add("2026-10-02", 2_000, category = "Shopping")
        add("2026-10-20", 5_000, Direction.IN, category = "Shopping")
        add("2026-10-03", 1_000, category = "Transport")

        val spending = spending()

        assertEquals(
            listOf(
                CategorySpending(categoryId("Shopping"), "Shopping", 3_000),
                CategorySpending(categoryId("Transport"), "Transport", -1_000),
            ),
            spending.categories,
        )
        assertEquals(3_000L, spending.incomeCents)
        assertEquals(1_000L, spending.expenseCents)
        assertEquals(2_000L, spending.netCents)
    }

    @Test
    fun aCategoryThatNetsToZeroIsLeftOut() = kontorTest(clock()) {
        add("2026-10-02", 5_000, category = "Shopping")
        add("2026-10-12", 5_000, Direction.IN, category = "Shopping")
        add("2026-10-03", 1_000, category = "Transport")

        val spending = spending()

        assertEquals(listOf(CategorySpending(categoryId("Transport"), "Transport", -1_000)), spending.categories)
        assertEquals(0L, spending.incomeCents)
        assertEquals(1_000L, spending.expenseCents)
        assertEquals(-1_000L, spending.netCents)
    }

    @Test
    fun aRefundInALaterMonthDoesNotReduceTheMonthOfThePurchase() = kontorTest(clock()) {
        add("2026-09-28", 6_000, category = "Shopping")
        add("2026-10-04", 6_000, Direction.IN, category = "Shopping")

        assertEquals(-6_000L, spending(YearMonth(2026, 9)).netCents)
        assertEquals(6_000L, spending(YearMonth(2026, 10)).netCents)
        assertEquals(6_000L, spending(YearMonth(2026, 10)).incomeCents)
        assertEquals(0L, spending(YearMonth(2026, 10)).expenseCents)
    }

    @Test
    fun incomeAndSpendingAreBothShownWithRealCategoryTotalsAndMonthNet() = kontorTest(clock()) {
        add("2026-10-01", 245_000, Direction.IN, category = "Einkommen", merchant = "Arbeitgeber")
        add("2026-10-02", 1_200, Direction.IN, merchant = "Unbekannt")
        add("2026-10-03", 4_000, category = "Wohnen")

        val spending = spending()

        assertEquals(
            listOf(
                CategorySpending(categoryId("Einkommen"), "Einkommen", 245_000),
                CategorySpending(categoryId("Wohnen"), "Wohnen", -4_000),
                CategorySpending(null, UNCATEGORIZED_LABEL, 1_200),
            ),
            spending.categories,
        )
        assertEquals(246_200L, spending.incomeCents)
        assertEquals(4_000L, spending.expenseCents)
        assertEquals(242_200L, spending.netCents)
    }

    @Test
    fun uncategorizedTransactionsNetOutcomesAndIncomesTogether() = kontorTest(clock()) {
        add("2026-10-02", 1_500)
        add("2026-10-03", 500, account = "Bargeld")
        add("2026-10-04", 300, Direction.IN)
        add("2026-10-05", 4_000, category = "Wohnen")

        val spending = spending()

        assertEquals(
            listOf(CategorySpending(categoryId("Wohnen"), "Wohnen", -4_000), CategorySpending(null, UNCATEGORIZED_LABEL, -1_700)),
            spending.categories,
        )
        assertEquals(0L, spending.incomeCents)
        assertEquals(5_700L, spending.expenseCents)
        assertEquals(-5_700L, spending.netCents)
    }

    @Test
    fun uncategorizedIncomeAndSpendingShowPositiveNetWhenIncomeIsLarger() = kontorTest(clock()) {
        add("2026-10-01", 245_000, Direction.IN, merchant = "Arbeitgeber")
        add("2026-10-02", 1_500, merchant = "Bäckerei")
        add("2026-10-03", 800, account = "Bargeld", merchant = "Kiosk")

        val spending = spending()

        assertEquals(listOf(CategorySpending(null, UNCATEGORIZED_LABEL, 242_700)), spending.categories)
        assertEquals(242_700L, spending.incomeCents)
        assertEquals(0L, spending.expenseCents)
        assertEquals(242_700L, spending.netCents)
    }

    @Test
    fun deletingACategoryMovesItsNetToOhneKategorie() = kontorTest(clock()) {
        add("2026-10-02", 2_000, category = "Sonstiges")
        service.deleteCategory(categoryId("Sonstiges"))

        assertEquals(listOf(CategorySpending(null, UNCATEGORIZED_LABEL, -2_000)), spending().categories)
    }

    @Test
    fun theChartAddsUpToTheNetTotalAndIsSortedByMagnitudeThenSignThenName() = kontorTest(clock()) {
        add("2026-10-01", 5_000, Direction.IN, category = "Einkommen")
        add("2026-10-02", 1_000, category = "Transport")
        add("2026-10-03", 1_000, category = "Abos")
        add("2026-10-04", 9_999, category = "Wohnen")
        add("2026-10-05", 333)
        add("2026-10-06", 100, Direction.IN, category = "Transport")
        add("2026-10-07", 900, category = "Gesundheit")
        add("2026-10-08", 1_000, Direction.IN, category = "Sonstiges")

        val spending = spending()

        assertEquals(
            listOf("Wohnen", "Einkommen", "Sonstiges", "Abos", "Gesundheit", "Transport", UNCATEGORIZED_LABEL),
            spending.categories.map { it.name },
        )
        assertEquals(spending.categories.sumOf { it.netCents }, spending.netCents)
        assertEquals(6_000L, spending.incomeCents)
        assertEquals(13_132L, spending.expenseCents)
        assertEquals(-7_132L, spending.netCents)
    }

    @Test
    fun anEmptyMonthHasZeroTotalsAndNoCategories() = kontorTest(clock()) {
        val spending = spending()

        assertEquals(0L, spending.netCents)
        assertEquals(0L, spending.incomeCents)
        assertEquals(0L, spending.expenseCents)
        assertEquals(emptyList(), spending.categories)
    }

    @Test
    fun customRangeCountsTransactionsInclusivelyAcrossMonths() = kontorTest(clock()) {
        add("2026-09-14", 9_000, category = "Lebensmittel")
        add("2026-09-15", 1_500, category = "Lebensmittel")
        add("2026-10-01", 2_000, Direction.IN, category = "Einkommen")
        add("2026-10-14", 500, account = "Bargeld", category = "Restaurant")
        add("2026-10-15", 8_000, category = "Shopping")

        val from = LocalDate(2026, 9, 15)
        val to = LocalDate(2026, 10, 14)
        val saved = service.saveOverviewRange(from, to)
        val spending = spending()

        assertEquals(SpendingPeriod.CustomRange(from, to), saved)
        assertEquals(SpendingPeriod.CustomRange(from, to), spending.period)
        assertNull(spending.month)
        assertEquals(october, spending.currentMonth)
        assertEquals(2_000L, spending.incomeCents)
        assertEquals(2_000L, spending.expenseCents)
        assertEquals(0L, spending.netCents)
        assertEquals(listOf("Einkommen", "Lebensmittel", "Restaurant"), spending.categories.map { it.name })
    }

    @Test
    fun singleDayCustomRangeIsAllowed() = kontorTest(clock()) {
        add("2026-10-16", 1_000, category = "Transport")
        add("2026-10-17", 2_500, category = "Restaurant")
        add("2026-10-18", 3_000, category = "Shopping")

        val day = LocalDate(2026, 10, 17)
        service.saveOverviewRange(day, day)
        val spending = spending()

        assertEquals(SpendingPeriod.CustomRange(day, day), spending.period)
        assertEquals(-2_500L, spending.netCents)
        assertEquals(listOf("Restaurant"), spending.categories.map { it.name })
    }

    @Test
    fun savedCustomRangePersistsAcrossRestartsUntilChangedOrCleared() {
        val file = Files.createTempFile("kontor-overview-range", ".db")
        try {
            val firstRange = SpendingPeriod.CustomRange(LocalDate(2026, 9, 10), LocalDate(2026, 10, 9))
            val secondRange = SpendingPeriod.CustomRange(LocalDate(2026, 8, 1), LocalDate(2026, 10, 31))

            runKontor(file, clock()) {
                assertNull(service.savedOverviewRange())
                service.saveOverviewRange(firstRange.from, firstRange.to)
            }

            runKontor(file, clock()) {
                assertEquals(firstRange, service.savedOverviewRange())
                assertEquals(firstRange, assertNotNull(service.overview().spending).period)
                // An explicit month query still works without overwriting the saved range.
                assertEquals(SpendingPeriod.Month(YearMonth(2026, 9)), assertNotNull(service.overview(YearMonth(2026, 9)).spending).period)
                assertEquals(firstRange, service.savedOverviewRange())

                service.saveOverviewRange(secondRange.from, secondRange.to)
            }

            runKontor(file, clock()) {
                assertEquals(secondRange, service.savedOverviewRange())
                assertEquals(secondRange, assertNotNull(service.overview().spending).period)

                service.clearOverviewRange()
            }

            runKontor(file, clock()) {
                assertNull(service.savedOverviewRange())
                assertEquals(SpendingPeriod.Month(october), assertNotNull(service.overview().spending).period)
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun savingRangeWithEndBeforeStartIsRejected() = kontorTest(clock()) {
        assertKontorError(KontorErrorKind.BAD_REQUEST) {
            service.saveOverviewRange(LocalDate(2026, 10, 15), LocalDate(2026, 10, 14))
        }
        assertNull(service.savedOverviewRange())
    }
}
