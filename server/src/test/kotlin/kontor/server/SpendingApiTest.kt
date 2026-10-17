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
 * The month's spending on Übersicht through the HTTP API. Server clock: 2026-10-17. Definition under test: per
 * Category, net spending = outgoing minus incoming of the month, kept only when above zero; the total is the sum of
 * those nets, so the chart always adds up.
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
        assertEquals(3_800L, spending.totalCents)
    }

    @Test
    fun onlyTransactionsOfTheRequestedMonthCount() = kontorTest(clock()) {
        add("2026-09-30", 7_000, category = "Lebensmittel")
        add("2026-10-01", 1_000, category = "Lebensmittel")
        add("2026-10-31", 2_000, category = "Lebensmittel")
        add("2026-11-01", 4_000, category = "Lebensmittel")

        assertEquals(3_000L, spending().totalCents)
        assertEquals(7_000L, spending("2026-09").totalCents)
        assertEquals(4_000L, spending("2026-11").totalCents)
        assertEquals(0L, spending("2026-08").totalCents)
        assertEquals(YearMonth(2026, 9), spending("2026-09").month)
    }

    @Test
    fun theDefaultMonthIsTheServersCurrentMonthInBerlinTime() = kontorTest(TestClock(Instant.parse("2026-09-30T22:30:00Z"))) {
        // 22:30 UTC on 30 September is 00:30 on 1 October in Berlin (CEST).
        add("2026-10-01", 1_000)

        val spending = spending()

        assertEquals(october, spending.month)
        assertEquals(october, spending.currentMonth)
        assertEquals(1_000L, spending.totalCents)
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
                CategorySpendingDto(categoryId("Shopping"), "Shopping", 7_500),
                CategorySpendingDto(categoryId("Lebensmittel"), "Lebensmittel", 3_000),
            ),
            spending.categories,
        )
        assertEquals(10_500L, spending.totalCents)
    }

    @Test
    fun aRefundOnlyNetsAgainstItsOwnCategory() = kontorTest(clock()) {
        add("2026-10-02", 5_000, category = "Shopping")
        add("2026-10-12", 5_000, Direction.IN, category = "Lebensmittel")

        val spending = spending()

        // The Lebensmittel refund exceeds its (zero) spending: it does not reduce Shopping or the total.
        assertEquals(listOf("Shopping"), spending.categories.map { it.name })
        assertEquals(5_000L, spending.totalCents)
    }

    @Test
    fun aCategoryWhoseRefundsExceedItsSpendingIsLeftOutAndCountsAsZero() = kontorTest(clock()) {
        add("2026-10-02", 2_000, category = "Shopping")
        add("2026-10-20", 5_000, Direction.IN, category = "Shopping")
        add("2026-10-03", 1_000, category = "Transport")

        val spending = spending()

        assertEquals(listOf("Transport"), spending.categories.map { it.name })
        assertEquals(1_000L, spending.totalCents)
    }

    @Test
    fun aRefundInALaterMonthDoesNotReduceTheMonthOfThePurchase() = kontorTest(clock()) {
        add("2026-09-28", 6_000, category = "Shopping")
        add("2026-10-04", 6_000, Direction.IN, category = "Shopping")

        assertEquals(6_000L, spending("2026-09").totalCents)
        assertEquals(0L, spending("2026-10").totalCents)
    }

    @Test
    fun incomeIsNotSpending() = kontorTest(clock()) {
        add("2026-10-01", 245_000, Direction.IN, category = "Einkommen", merchant = "Arbeitgeber")
        add("2026-10-02", 1_200, Direction.IN, merchant = "Unbekannt") // uncategorized incoming
        add("2026-10-03", 4_000, category = "Wohnen")

        val spending = spending()

        assertEquals(4_000L, spending.totalCents)
        assertEquals(listOf("Wohnen"), spending.categories.map { it.name })
    }

    @Test
    fun uncategorizedTransactionsFormAnOhneKategorieBucket() = kontorTest(clock()) {
        add("2026-10-02", 1_500)
        add("2026-10-03", 500, account = "Bargeld")
        add("2026-10-04", 300, Direction.IN) // incoming without a Category is not known to be a refund: it nets nothing
        add("2026-10-05", 4_000, category = "Wohnen")

        val spending = spending()

        assertEquals(
            listOf(CategorySpendingDto(categoryId("Wohnen"), "Wohnen", 4_000), CategorySpendingDto(null, UNCATEGORIZED_LABEL, 2_000)),
            spending.categories,
        )
        assertEquals(6_000L, spending.totalCents)
    }

    @Test
    fun uncategorizedIncomeDoesNotWipeOutUncategorizedSpending() = kontorTest(clock()) {
        // A salary still waiting for (or without) a Vorschlag must not cancel what left the Account.
        add("2026-10-01", 245_000, Direction.IN, merchant = "Arbeitgeber")
        add("2026-10-02", 1_500, merchant = "Bäckerei")
        add("2026-10-03", 800, account = "Bargeld", merchant = "Kiosk")

        val spending = spending()

        assertEquals(listOf(CategorySpendingDto(null, UNCATEGORIZED_LABEL, 2_300)), spending.categories)
        assertEquals(2_300L, spending.totalCents)
    }

    @Test
    fun aTransactionWithASuggestedCategoryCountsInThatCategory() = kontorTest(clock()) {
        // A suggested Category is stored as the Transaction's categoryId (marked "Vorschlag" elsewhere).
        add("2026-10-02", 899, category = "Abos", merchant = "Netflix")

        assertEquals(listOf(CategorySpendingDto(categoryId("Abos"), "Abos", 899)), spending().categories)
    }

    @Test
    fun deletingACategoryMovesItsSpendingToOhneKategorie() = kontorTest(clock()) {
        add("2026-10-02", 2_000, category = "Sonstiges")
        client.delete("/api/categories/${categoryId("Sonstiges")}")

        assertEquals(listOf(CategorySpendingDto(null, UNCATEGORIZED_LABEL, 2_000)), spending().categories)
    }

    @Test
    fun theChartAddsUpToTheTotalAndIsSortedByAmountThenName() = kontorTest(clock()) {
        add("2026-10-02", 1_000, category = "Transport")
        add("2026-10-03", 1_000, category = "Abos")
        add("2026-10-04", 9_999, category = "Wohnen")
        add("2026-10-05", 333)
        add("2026-10-06", 100, Direction.IN, category = "Transport")
        add("2026-10-07", 900, category = "Gesundheit")

        val spending = spending()

        // Wohnen 99,99; Abos 10,00; Gesundheit and Transport 9,00 each (name order); Ohne Kategorie 3,33.
        assertEquals(listOf("Wohnen", "Abos", "Gesundheit", "Transport", UNCATEGORIZED_LABEL), spending.categories.map { it.name })
        assertEquals(spending.categories.sumOf { it.spentCents }, spending.totalCents)
        assertEquals(13_132L, spending.totalCents)
    }

    @Test
    fun anEmptyMonthHasNoSpending() = kontorTest(clock()) {
        val spending = spending()

        assertEquals(0L, spending.totalCents)
        assertEquals(emptyList(), spending.categories)
    }

    @Test
    fun anInvalidMonthIsRejected() = kontorTest(clock()) {
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/overview?month=2026-13").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/overview?month=oktober").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/overview?month=").status)
    }
}
