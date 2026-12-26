package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.CategoryDto
import kontor.shared.CategorySpendingDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.OverviewDto
import kontor.shared.SpendingDto
import kontor.shared.TransactionDto
import kontor.shared.UNCATEGORIZED_LABEL
import kontor.shared.UpdateTransactionRequest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Instant

/**
 * The month's overview on Übersicht through the HTTP API. Server clock: 2026-10-17. Definition under test: per
 * Category (including "Ohne Kategorie"), signed net = incoming minus outgoing of the month, kept whenever non-zero;
 * incomeCents sums positive-net categories, expenseCents sums negative-net categories as a positive magnitude, and
 * netCents = incomeCents - expenseCents = sum of all category nets.
 */
class SpendingApiTest {
    private val october = YearMonth(2026, 10)
    private fun clock() = TestClock(Instant.parse("2026-10-17T10:00:00Z"))

    private suspend fun TestKontor.accountId(name: String) = client.get("/api/accounts").body<List<AccountDto>>().single { it.name == name }.id
    private suspend fun TestKontor.categoryId(name: String) = client.get("/api/categories").body<List<CategoryDto>>().single { it.name == name }.id

    /** Creates a manual Transaction; [category] sets its Category afterwards. */
    private suspend fun TestKontor.add(
        date: String,
        cents: Long,
        direction: Direction = Direction.OUT,
        account: String = "Giro",
        category: String? = null,
        merchant: String = "Händler",
    ) {
        val created: TransactionDto = client.post("/api/transactions") {
            contentType(ContentType.Application.Json)
            setBody(CreateTransactionRequest(accountId(account), LocalDate.parse(date), cents, direction, merchant))
        }.body()
        if (category != null) {
            client.put("/api/transactions/${created.id}") {
                contentType(ContentType.Application.Json)
                setBody(UpdateTransactionRequest(categoryId = categoryId(category)))
            }
        }
    }

    private suspend fun TestKontor.spending(month: String? = null): SpendingDto {
        val overview: OverviewDto = client.get("/api/overview" + (month?.let { "?month=$it" } ?: "")).body()
        return assertNotNull(overview.spending)
    }

    @Test
    fun theMonthTotalCountsEveryOutgoingTransactionAcrossAccountsIncludingBargeld() = kontorTest(clock()) {
        add("2026-10-03", 2_000, account = "Giro", category = "Lebensmittel")
        add("2026-10-17", 550, account = "Bargeld", category = "Restaurant")
        add("2026-10-09", 1_250, account = "Giro") // uncategorized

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
        assertEquals(-7_000L, spending("2026-09").netCents)
        assertEquals(-4_000L, spending("2026-11").netCents)
        assertEquals(0L, spending("2026-08").netCents)
        assertEquals(YearMonth(2026, 9), spending("2026-09").month)
    }

    @Test
    fun theDefaultMonthIsTheServersCurrentMonthInBerlinTime() = kontorTest(TestClock(Instant.parse("2026-09-30T22:30:00Z"))) {
        // 22:30 UTC on 30 September is 00:30 on 1 October in Berlin (CEST).
        add("2026-10-01", 1_000)

        val spending = spending()

        assertEquals(october, spending.month)
        assertEquals(october, spending.currentMonth)
        assertEquals(-1_000L, spending.netCents)
    }

    @Test
    fun anEarlierMonthStillReportsTheCurrentMonth() = kontorTest(clock()) {
        assertEquals(october, spending("2026-03").currentMonth)
    }

    @Test
    fun aRefundIsNettedOutOfItsCategory() = kontorTest(clock()) {
        add("2026-10-02", 10_000, category = "Shopping", merchant = "Zalando")
        add("2026-10-12", 2_500, Direction.IN, category = "Shopping", merchant = "Zalando")
        add("2026-10-05", 3_000, category = "Lebensmittel")

        val spending = spending()

        assertEquals(
            listOf(
                CategorySpendingDto(categoryId("Shopping"), "Shopping", -7_500),
                CategorySpendingDto(categoryId("Lebensmittel"), "Lebensmittel", -3_000),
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
                CategorySpendingDto(categoryId("Shopping"), "Shopping", 3_000),
                CategorySpendingDto(categoryId("Transport"), "Transport", -1_000),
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

        assertEquals(listOf(CategorySpendingDto(categoryId("Transport"), "Transport", -1_000)), spending.categories)
        assertEquals(0L, spending.incomeCents)
        assertEquals(1_000L, spending.expenseCents)
        assertEquals(-1_000L, spending.netCents)
    }

    @Test
    fun aRefundInALaterMonthDoesNotReduceTheMonthOfThePurchase() = kontorTest(clock()) {
        add("2026-09-28", 6_000, category = "Shopping")
        add("2026-10-04", 6_000, Direction.IN, category = "Shopping")

        assertEquals(-6_000L, spending("2026-09").netCents)
        assertEquals(6_000L, spending("2026-10").netCents)
        assertEquals(6_000L, spending("2026-10").incomeCents)
        assertEquals(0L, spending("2026-10").expenseCents)
    }

    @Test
    fun incomeAndSpendingAreBothShownWithRealCategoryTotalsAndMonthNet() = kontorTest(clock()) {
        add("2026-10-01", 245_000, Direction.IN, category = "Einkommen", merchant = "Arbeitgeber")
        add("2026-10-02", 1_200, Direction.IN, merchant = "Unbekannt") // uncategorized incoming
        add("2026-10-03", 4_000, category = "Wohnen")

        val spending = spending()

        assertEquals(
            listOf(
                CategorySpendingDto(categoryId("Einkommen"), "Einkommen", 245_000),
                CategorySpendingDto(categoryId("Wohnen"), "Wohnen", -4_000),
                CategorySpendingDto(null, UNCATEGORIZED_LABEL, 1_200),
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
            listOf(CategorySpendingDto(categoryId("Wohnen"), "Wohnen", -4_000), CategorySpendingDto(null, UNCATEGORIZED_LABEL, -1_700)),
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

        assertEquals(listOf(CategorySpendingDto(null, UNCATEGORIZED_LABEL, 242_700)), spending.categories)
        assertEquals(242_700L, spending.incomeCents)
        assertEquals(0L, spending.expenseCents)
        assertEquals(242_700L, spending.netCents)
    }

    @Test
    fun aTransactionWithASuggestedCategoryCountsInThatCategory() = kontorTest(clock()) {
        // A suggested Category is stored as the Transaction's categoryId (marked "Vorschlag" elsewhere).
        add("2026-10-02", 899, category = "Abos", merchant = "Netflix")

        assertEquals(listOf(CategorySpendingDto(categoryId("Abos"), "Abos", -899)), spending().categories)
    }

    @Test
    fun deletingACategoryMovesItsNetToOhneKategorie() = kontorTest(clock()) {
        add("2026-10-02", 2_000, category = "Sonstiges")
        client.delete("/api/categories/${categoryId("Sonstiges")}")

        assertEquals(listOf(CategorySpendingDto(null, UNCATEGORIZED_LABEL, -2_000)), spending().categories)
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

        // Wohnen -99,99; Einkommen +50,00; Sonstiges +10,00 before Abos -10,00; Gesundheit and Transport -9,00 (name order); Ohne Kategorie -3,33.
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
    fun anInvalidMonthIsRejected() = kontorTest(clock()) {
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/overview?month=2026-13").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/overview?month=oktober").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/overview?month=").status)
    }
}
