package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.CategoryDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.ImportRuleRequest
import kontor.shared.SelectorType
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** `GET /api/transactions` search and filters (month, Category, Account), through the HTTP API. */
class TransactionsFilterApiTest {
    private val label = "Sparkasse"

    private suspend fun TestKontor.accounts(): List<AccountDto> = client.get("/api/accounts").body()
    private suspend fun TestKontor.account(name: String) = accounts().single { it.name == name }
    private suspend fun TestKontor.category(name: String) = client.get("/api/categories").body<List<CategoryDto>>().single { it.name == name }

    private suspend fun TestKontor.list(
        month: String? = null,
        categoryId: Long? = null,
        accountId: Long? = null,
        q: String? = null,
    ): List<TransactionDto> = listResponse(month, categoryId, accountId, q).body()

    private suspend fun TestKontor.listResponse(
        month: String? = null,
        categoryId: Long? = null,
        accountId: Long? = null,
        q: String? = null,
    ): HttpResponse = client.get("/api/transactions") {
        month?.let { parameter("month", it) }
        categoryId?.let { parameter("categoryId", it) }
        accountId?.let { parameter("accountId", it) }
        q?.let { parameter("q", it) }
    }

    private suspend fun TestKontor.manual(account: String, date: LocalDate, merchant: String, note: String? = null): TransactionDto =
        client.post("/api/transactions") {
            contentType(ContentType.Application.Json)
            setBody(CreateTransactionRequest(account(account).id, date, 500, Direction.OUT, merchant, note))
        }.body()

    private suspend fun TestKontor.categorize(tx: TransactionDto, category: CategoryDto) {
        client.put("/api/transactions/${tx.id}") {
            contentType(ContentType.Application.Json)
            setBody(UpdateTransactionRequest(categoryId = category.id))
        }
    }

    /** Three imported Giro Transactions in March 2026: Markt Beispiel 10th, Bäckerei Muster 11th, Café Beispiel 12th. */
    private suspend fun TestKontor.importedMarch() {
        client.post("/api/import-rules") {
            contentType(ContentType.Application.Json)
            setBody(ImportRuleRequest(SelectorType.LABEL, label, account("Giro").id, LocalDate(2026, 3, 1)))
        }
        mailbox.add("saldo-1", Instant.parse("2026-03-10T09:00:00Z"), labels = setOf(label))
        mailbox.add("saldo-2", Instant.parse("2026-03-11T09:00:00Z"), labels = setOf(label))
        mailbox.add("saldo-3", Instant.parse("2026-03-12T09:00:00Z"), labels = setOf(label))
        client.post("/api/pull")
    }

    private fun List<TransactionDto>.merchants() = map { it.merchant }

    @Test
    fun withoutFiltersEverythingIsListed() = kontorTest {
        importedMarch()
        manual("Bargeld", LocalDate(2026, 2, 20), "Bäckerei Schmidt")
        assertEquals(4, list().size)
    }

    @Test
    fun searchMatchesTheMerchantCaseInsensitivelyAsASubstring() = kontorTest {
        importedMarch()
        assertEquals(listOf("Café Beispiel", "Markt Beispiel"), list(q = "BEISPIEL").merchants().sorted())
        assertEquals(listOf("Bäckerei Muster"), list(q = "ckerei mus").merchants())
    }

    @Test
    fun searchIsCaseInsensitiveForUmlautsToo() = kontorTest {
        importedMarch()
        assertEquals(listOf("Bäckerei Muster"), list(q = "BÄCKEREI").merchants())
        assertEquals(listOf("Café Beispiel"), list(q = "café").merchants())
    }

    @Test
    fun searchAlsoMatchesTheNote() = kontorTest {
        importedMarch()
        manual("Bargeld", LocalDate(2026, 3, 13), "Kiosk", note = "Geschenk für Oma")
        assertEquals(listOf("Kiosk"), list(q = "oma").merchants())
        assertEquals(listOf("Kiosk"), list(q = "geschenk FÜR").merchants())
    }

    @Test
    fun searchTreatsPercentAndUnderscoreLiterally() = kontorTest {
        manual("Bargeld", LocalDate(2026, 3, 13), "Kiosk", note = "100% Rabatt")
        manual("Bargeld", LocalDate(2026, 3, 13), "Laden")
        assertEquals(listOf("Kiosk"), list(q = "100%").merchants())
        assertEquals(emptyList(), list(q = "_"))
    }

    @Test
    fun aBlankSearchDoesNotFilter() = kontorTest {
        importedMarch()
        assertEquals(3, list(q = "   ").size)
    }

    @Test
    fun monthFiltersByTheTransactionDate() = kontorTest {
        importedMarch()
        manual("Bargeld", LocalDate(2026, 2, 28), "Februar")
        manual("Bargeld", LocalDate(2026, 4, 1), "April")
        assertEquals(listOf("Februar"), list(month = "2026-02").merchants())
        assertEquals(listOf("April"), list(month = "2026-04").merchants())
        assertEquals(3, list(month = "2026-03").size)
        assertEquals(emptyList(), list(month = "2025-03"))
    }

    @Test
    fun accountFiltersByAccount() = kontorTest {
        importedMarch()
        manual("Bargeld", LocalDate(2026, 3, 13), "Kiosk")
        assertEquals(listOf("Kiosk"), list(accountId = account("Bargeld").id).merchants())
        assertEquals(3, list(accountId = account("Giro").id).size)
    }

    @Test
    fun categoryFiltersByCategory() = kontorTest {
        importedMarch()
        val food = category("Lebensmittel")
        val markt = list(q = "Markt").single()
        categorize(markt, food)
        categorize(list(q = "Café").single(), category("Restaurant"))
        assertEquals(listOf(markt.id), list(categoryId = food.id).map { it.id })
    }

    @Test
    fun filtersCombineWithAnd() = kontorTest {
        importedMarch()
        val kiosk = manual("Bargeld", LocalDate(2026, 3, 13), "Kiosk Beispiel")
        manual("Bargeld", LocalDate(2026, 2, 13), "Kiosk Beispiel")
        val food = category("Lebensmittel")
        categorize(kiosk, food)
        categorize(list(q = "Markt").single(), food)

        val bargeld = account("Bargeld").id
        assertEquals(listOf(kiosk.id), list(month = "2026-03", categoryId = food.id, accountId = bargeld, q = "beispiel").map { it.id })
        assertEquals(emptyList(), list(month = "2026-03", categoryId = food.id, accountId = bargeld, q = "markt"))
        assertEquals(listOf("Kiosk Beispiel", "Markt Beispiel"), list(month = "2026-03", categoryId = food.id).merchants().sorted())
    }

    @Test
    fun filteredListKeepsNewestFirst() = kontorTest {
        importedMarch()
        assertEquals(listOf(12, 11, 10), list(month = "2026-03").map { it.date.day })
    }

    @Test
    fun aMalformedMonthOrIdIsRejected() = kontorTest {
        for (month in listOf("2026-3", "2026-13", "März", "2026-03-01")) {
            assertEquals(HttpStatusCode.BadRequest, listResponse(month = month).status, month)
        }
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/transactions?categoryId=abc").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/transactions?accountId=abc").status)
    }
}
