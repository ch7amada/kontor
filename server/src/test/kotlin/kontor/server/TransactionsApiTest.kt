package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.AccountKind
import kontor.shared.OverviewDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.Origin
import kontor.shared.TransactionDto
import kotlinx.datetime.LocalDate
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class TransactionsApiTest {
    private suspend fun TestKontor.accounts(): List<AccountDto> = client.get("/api/accounts").body()
    private suspend fun TestKontor.bargeld(): AccountDto = accounts().single { it.name == "Bargeld" }
    private suspend fun TestKontor.transactions(): List<TransactionDto> = client.get("/api/transactions").body()

    private suspend fun TestKontor.create(r: CreateTransactionRequest) = client.post("/api/transactions") {
        contentType(ContentType.Application.Json)
        setBody(r)
    }

    private fun request(accountId: Long, cents: Long = 1250, direction: Direction = Direction.OUT) =
        CreateTransactionRequest(accountId, LocalDate(2026, 3, 12), cents, direction, "Bäckerei Schmidt", "Brötchen")

    @Test
    fun accountsGiroAndBargeldExistOnFirstStart() = kontorTest {
        assertEquals(listOf("Giro", "Bargeld"), accounts().map { it.name })
    }

    @Test
    fun accountsCarryAStableKindAlsoInTheOverview() = kontorTest {
        assertEquals(listOf(AccountKind.GIRO, AccountKind.CASH), accounts().map { it.kind })
        val balances = client.get("/api/overview").body<OverviewDto>().balances
        assertEquals(listOf(AccountKind.GIRO, AccountKind.CASH), balances.map { it.kind })
    }

    @Test
    fun dataSurvivesRestartAndAccountsAreNotSeededTwice() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runServer(file) { create(request(bargeld().id)) }
            runServer(file) {
                assertEquals(listOf("Giro", "Bargeld"), accounts().map { it.name })
                assertEquals(1, transactions().size)
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun createdBargeldTransactionIsListed() = kontorTest {
        val bargeld = bargeld()
        val response = create(request(bargeld.id))
        assertEquals(HttpStatusCode.Created, response.status)
        val created: TransactionDto = response.body()

        assertEquals(
            listOf(
                TransactionDto(
                    id = created.id,
                    accountId = bargeld.id,
                    date = LocalDate(2026, 3, 12),
                    amountCents = -1250,
                    direction = Direction.OUT,
                    merchant = "Bäckerei Schmidt",
                    note = "Brötchen",
                    origin = Origin.MANUAL,
                    createdAt = Instant.parse("2026-03-14T09:30:00Z"),
                ),
            ),
            transactions(),
        )
        assertEquals(created, transactions().single())
    }

    @Test
    fun createdAtFollowsTheClock() = kontorTest {
        val id = bargeld().id
        create(request(id))
        clock.now = Instant.parse("2026-03-15T18:00:00Z")
        create(request(id))
        assertEquals(
            setOf(Instant.parse("2026-03-14T09:30:00Z"), Instant.parse("2026-03-15T18:00:00Z")),
            transactions().map { it.createdAt }.toSet(),
        )
    }

    @Test
    fun incomingTransactionHasPositiveCents() = kontorTest {
        create(request(bargeld().id, cents = 5000, direction = Direction.IN))
        val listed = transactions().single()
        assertEquals(5000, listed.amountCents)
        assertEquals(Direction.IN, listed.direction)
    }

    @Test
    fun amountsStayExactCents() = kontorTest {
        // Above 2^53 a double could not represent this exactly.
        val big = 9_007_199_254_740_993L
        create(request(bargeld().id, cents = big))
        create(request(bargeld().id, cents = 1))
        assertEquals(setOf(-big, -1L), transactions().map { it.amountCents }.toSet())
    }

    @Test
    fun fractionalAmountIsRejected() = kontorTest {
        val response = client.post("/api/transactions") {
            contentType(ContentType.Application.Json)
            setBody(
                """{"accountId":${bargeld().id},"date":"2026-03-12","amountCents":12.5,""" +
                    """"direction":"OUT","merchant":"X"}""",
            )
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun invalidRequestsAreRejected() = kontorTest {
        val id = bargeld().id
        assertEquals(HttpStatusCode.BadRequest, create(request(id, cents = 0)).status)
        assertEquals(HttpStatusCode.BadRequest, create(request(id, cents = -5)).status)
        assertEquals(HttpStatusCode.BadRequest, create(request(id).copy(merchant = "  ")).status)
        assertEquals(HttpStatusCode.NotFound, create(request(accountId = 9999)).status)
        assertEquals(emptyList(), transactions())
    }

    @Test
    fun listIsNewestDateFirst() = kontorTest {
        val id = bargeld().id
        for (day in listOf(5, 20, 12)) create(request(id).copy(date = LocalDate(2026, 3, day)))
        assertEquals(listOf(20, 12, 5), transactions().map { it.date.day })
    }
}
