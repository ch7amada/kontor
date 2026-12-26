package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.ApiError
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.ImportRuleRequest
import kontor.shared.OriginalAmountDto
import kontor.shared.OverviewDto
import kontor.shared.ResolveEmailRequest
import kontor.shared.ResolveTransactionRequest
import kontor.shared.ReviewEmailDto
import kontor.shared.SelectorType
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * The optional Original Amount of a Transaction (amount and currency it was charged in when that was not EUR), through
 * the HTTP API. It is kept for reference only: totals are always the EUR amount.
 */
class OriginalAmountApiTest {
    private val label = "Sparkasse"
    private val dollars = OriginalAmountDto(1_500, "USD")

    private suspend fun TestKontor.account(name: String) = client.get("/api/accounts").body<List<AccountDto>>().single { it.name == name }
    private suspend fun TestKontor.transactions(): List<TransactionDto> = client.get("/api/transactions").body()

    private suspend fun TestKontor.create(original: OriginalAmountDto?, cents: Long = 1_380): HttpResponse =
        client.post("/api/transactions") {
            contentType(ContentType.Application.Json)
            setBody(CreateTransactionRequest(account("Bargeld").id, LocalDate(2026, 3, 12), cents, Direction.OUT, "Diner New York", originalAmount = original))
        }

    private suspend fun TestKontor.update(id: Long, request: UpdateTransactionRequest): HttpResponse =
        client.put("/api/transactions/$id") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }

    @Test
    fun aManualTransactionKeepsItsOriginalAmount() = kontorTest {
        val created: TransactionDto = create(dollars).body()

        assertEquals(dollars, created.originalAmount)
        assertEquals(dollars, transactions().single().originalAmount)
        assertEquals(-1_380L, transactions().single().amountCents)
    }

    @Test
    fun theOriginalAmountIsOptional() = kontorTest {
        assertEquals(HttpStatusCode.Created, create(null).status)
        assertNull(transactions().single().originalAmount)
    }

    @Test
    fun totalsCountOnlyTheEuroAmount() = kontorTest(TestClock(Instant.parse("2026-03-14T09:30:00Z"))) {
        create(OriginalAmountDto(1_000_000, "JPY"), cents = 6_000)

        val overview: OverviewDto = client.get("/api/overview").body()
        assertEquals(-6_000L, overview.spending!!.netCents)
        assertEquals(6_000L, overview.spending!!.expenseCents)
    }

    @Test
    fun anInvalidOriginalAmountIsRejected() = kontorTest {
        for (invalid in listOf(OriginalAmountDto(1_500, "usd"), OriginalAmountDto(1_500, "US"), OriginalAmountDto(1_500, "USDX"), OriginalAmountDto(1_500, "EUR"), OriginalAmountDto(0, "USD"))) {
            assertEquals(HttpStatusCode.BadRequest, create(invalid).status, invalid.toString())
        }
        assertEquals(emptyList(), transactions())
    }

    @Test
    fun theOriginalAmountOfAManualTransactionCanBeSetChangedAndCleared() = kontorTest {
        val created: TransactionDto = create(null).body()

        assertEquals(dollars, update(created.id, UpdateTransactionRequest(originalAmount = dollars)).body<TransactionDto>().originalAmount)
        // Omitted means unchanged.
        assertEquals(dollars, update(created.id, UpdateTransactionRequest(note = "Frühstück")).body<TransactionDto>().originalAmount)
        val pounds = OriginalAmountDto(1_200, "GBP")
        assertEquals(pounds, update(created.id, UpdateTransactionRequest(originalAmount = pounds)).body<TransactionDto>().originalAmount)
        assertNull(update(created.id, UpdateTransactionRequest(clearOriginalAmount = true)).body<TransactionDto>().originalAmount)

        assertEquals(HttpStatusCode.BadRequest, update(created.id, UpdateTransactionRequest(originalAmount = OriginalAmountDto(1, "EUR"))).status)
        assertEquals(
            HttpStatusCode.BadRequest,
            update(created.id, UpdateTransactionRequest(originalAmount = dollars, clearOriginalAmount = true)).status,
        )
        assertNull(transactions().single().originalAmount)
    }

    @Test
    fun anImportedTransactionsOriginalAmountIsLocked() = kontorTest {
        client.post("/api/import-rules") {
            contentType(ContentType.Application.Json)
            setBody(ImportRuleRequest(SelectorType.LABEL, label, account("Giro").id, LocalDate(2026, 3, 1)))
        }
        mailbox.add("netto-single", Instant.parse("2026-03-13T09:15:00Z"), labels = setOf(label))
        client.post("/api/pull")
        val imported = transactions().single()

        val response = update(imported.id, UpdateTransactionRequest(originalAmount = dollars))

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals(IMPORTED_FIELD_LOCKED, response.body<ApiError>().code)
        assertEquals(listOf(imported), transactions())
    }

    @Test
    fun aTransactionEnteredInPruefenKeepsItsOriginalAmount() = kontorTest {
        client.post("/api/import-rules") {
            contentType(ContentType.Application.Json)
            setBody(ImportRuleRequest(SelectorType.LABEL, label, account("Giro").id, LocalDate(2026, 3, 1)))
        }
        mailbox.add("unreadable-line", Instant.parse("2026-03-13T09:15:00Z"), labels = setOf(label))
        client.post("/api/pull")
        val email = client.get("/api/review/emails").body<List<ReviewEmailDto>>().single()
        val line = ResolveTransactionRequest(LocalDate(2026, 3, 13), 4_500, Direction.OUT, "Tankstelle Muster", originalAmount = OriginalAmountDto(52_00, "CHF"))

        val response = client.post("/api/review/emails/${email.id}/transactions") {
            contentType(ContentType.Application.Json)
            setBody(ResolveEmailRequest(account("Giro").id, listOf(line)))
        }

        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals(OriginalAmountDto(52_00, "CHF"), transactions().single().originalAmount)
        val invalid = line.copy(originalAmount = OriginalAmountDto(1, "chf"))
        mailbox.add("unreadable-line", Instant.parse("2026-03-13T10:15:00Z"), labels = setOf(label), messageId = "<second@test>")
        client.post("/api/pull")
        val second = client.get("/api/review/emails").body<List<ReviewEmailDto>>().single()
        assertEquals(
            HttpStatusCode.BadRequest,
            client.post("/api/review/emails/${second.id}/transactions") {
                contentType(ContentType.Application.Json)
                setBody(ResolveEmailRequest(account("Giro").id, listOf(invalid)))
            }.status,
        )
    }
}
