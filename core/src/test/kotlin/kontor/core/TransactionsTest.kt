package kontor.core

import kotlinx.datetime.LocalDate
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class TransactionsTest {
    private fun TestKontor.bargeld() = service.accounts().single { it.name == "Bargeld" }

    private fun request(accountId: Long, cents: Long = 1250, direction: Direction = Direction.OUT) =
        CreateTransactionRequest(accountId, LocalDate(2026, 3, 12), cents, direction, "Bäckerei Schmidt", "Brötchen")

    @Test
    fun accountsGiroAndBargeldExistOnFirstStart() = kontorTest {
        assertEquals(listOf("Giro", "Bargeld"), service.accounts().map { it.name })
    }

    @Test
    fun accountsCarryAStableKindAlsoInTheOverview() = kontorTest {
        assertEquals(listOf(AccountKind.GIRO, AccountKind.CASH), service.accounts().map { it.kind })
        assertEquals(listOf(AccountKind.GIRO, AccountKind.CASH), service.overview().balances.map { it.kind })
    }

    @Test
    fun dataSurvivesRestartAndAccountsAreNotSeededTwice() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runKontor(file) { service.createTransaction(request(bargeld().id)) }
            runKontor(file) {
                assertEquals(listOf("Giro", "Bargeld"), service.accounts().map { it.name })
                assertEquals(1, service.transactions().size)
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun createdBargeldTransactionIsListed() = kontorTest {
        val bargeld = bargeld()
        val created = service.createTransaction(request(bargeld.id))

        assertEquals(
            listOf(
                Transaction(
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
            service.transactions(),
        )
        assertEquals(created, service.transactions().single())
    }

    @Test
    fun createdAtFollowsTheClock() = kontorTest {
        val id = bargeld().id
        service.createTransaction(request(id))
        clock.now = Instant.parse("2026-03-15T18:00:00Z")
        service.createTransaction(request(id))
        assertEquals(
            setOf(Instant.parse("2026-03-14T09:30:00Z"), Instant.parse("2026-03-15T18:00:00Z")),
            service.transactions().map { it.createdAt }.toSet(),
        )
    }

    @Test
    fun incomingTransactionHasPositiveCents() = kontorTest {
        service.createTransaction(request(bargeld().id, cents = 5000, direction = Direction.IN))
        val listed = service.transactions().single()
        assertEquals(5000, listed.amountCents)
        assertEquals(Direction.IN, listed.direction)
    }

    @Test
    fun amountsStayExactCents() = kontorTest {
        val big = 9_007_199_254_740_993L
        service.createTransaction(request(bargeld().id, cents = big))
        service.createTransaction(request(bargeld().id, cents = 1))
        assertEquals(setOf(-big, -1L), service.transactions().map { it.amountCents }.toSet())
    }

    @Test
    fun invalidRequestsAreRejected() = kontorTest {
        val id = bargeld().id
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.createTransaction(request(id, cents = 0)) }
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.createTransaction(request(id, cents = -5)) }
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.createTransaction(request(id).copy(merchant = "  ")) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.createTransaction(request(accountId = 9999)) }
        assertEquals(emptyList(), service.transactions())
    }

    @Test
    fun listIsNewestDateFirst() = kontorTest {
        val id = bargeld().id
        for (day in listOf(5, 20, 12)) service.createTransaction(request(id).copy(date = LocalDate(2026, 3, day)))
        assertEquals(listOf(20, 12, 5), service.transactions().map { it.date.day })
    }
}
