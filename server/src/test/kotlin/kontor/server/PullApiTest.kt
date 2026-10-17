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
import kontor.shared.Direction
import kontor.shared.ImportRuleDto
import kontor.shared.ImportRuleRequest
import kontor.shared.Origin
import kontor.shared.PullResultDto
import kontor.shared.SelectorType
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Pull and Extraction through the HTTP API, with the fake Mailbox loaded from `.eml` fixtures. */
class PullApiTest {
    // 10:15 in Europe/Berlin on 2026-03-13.
    private val arrived = Instant.parse("2026-03-13T09:15:00Z")
    private val label = "Sparkasse"

    private suspend fun TestKontor.accounts(): List<AccountDto> = client.get("/api/accounts").body()
    private suspend fun TestKontor.giro() = accounts().single { it.name == "Giro" }
    private suspend fun TestKontor.transactions(): List<TransactionDto> = client.get("/api/transactions").body()
    private suspend fun TestKontor.status(): StatusDto = client.get("/api/status").body()

    private suspend fun TestKontor.rule(
        type: SelectorType = SelectorType.LABEL,
        selector: String = label,
        accountId: Long? = null,
        start: LocalDate = LocalDate(2026, 3, 1),
    ): ImportRuleDto = client.post("/api/import-rules") {
        contentType(ContentType.Application.Json)
        setBody(ImportRuleRequest(type, selector, accountId ?: giro().id, start))
    }.body()

    private suspend fun TestKontor.pull(): PullResultDto {
        val response = client.post("/api/pull")
        assertEquals(HttpStatusCode.OK, response.status)
        return response.body()
    }

    /** Amounts of the Transactions, oldest id first, as `merchant to cents`. */
    private suspend fun TestKontor.booked() = transactions().sortedBy { it.id }.map { it.merchant to it.amountCents }

    @Test
    fun oneLineEmailBecomesOneTransactionOnTheRulesAccount() = kontorTest {
        val giro = giro()
        rule(accountId = giro.id)
        mailbox.add("netto-single", arrived, labels = setOf(label))

        val result = pull()

        assertEquals(PullResultDto(newEmails = 1, transactions = 1), result)
        val tx = transactions().single()
        assertEquals("Markt Beispiel", tx.merchant)
        assertEquals(-2347, tx.amountCents)
        assertEquals(Direction.OUT, tx.direction)
        assertEquals(giro.id, tx.accountId)
        assertEquals(Origin.EMAIL, tx.origin)
    }

    @Test
    fun theTransactionIsDatedTheDayTheEmailArrivedInBerlin() = kontorTest {
        rule()
        // 23:30 UTC on the 13th is already the 14th in Berlin (UTC+1 in March).
        mailbox.add("netto-single", Instant.parse("2026-03-13T23:30:00Z"), labels = setOf(label))

        pull()

        assertEquals(LocalDate(2026, 3, 14), transactions().single().date)
    }

    @Test
    fun everyLineOfAnEmailBecomesItsOwnTransaction() = kontorTest {
        rule()
        mailbox.add("multi-line", arrived, labels = setOf(label))

        val result = pull()

        assertEquals(PullResultDto(newEmails = 1, transactions = 3), result)
        assertEquals(
            listOf("Markt Beispiel" to -890L, "Bäckerei Muster" to -315L, "Erstattung Versand GmbH" to 1200L),
            booked(),
        )
        assertEquals(listOf(Direction.OUT, Direction.OUT, Direction.IN), transactions().sortedBy { it.id }.map { it.direction })
    }

    @Test
    fun germanAmountsParseToExactSignedCents() = kontorTest {
        rule()
        mailbox.add("thousands", arrived, labels = setOf(label))
        mailbox.add("income", arrived, labels = setOf(label))

        pull()

        assertEquals(
            setOf("Möbelhaus Beispiel" to -123_456L, "Muster Arbeitgeber GmbH" to 245_000L),
            booked().toSet(),
        )
    }

    @Test
    fun theTextPartOfAQuotedPrintableMultipartEmailIsRead() = kontorTest {
        rule()
        mailbox.add("multipart-qp", arrived, labels = setOf(label))

        pull()

        assertEquals(listOf("Café Beispiel" to -450L), booked())
    }
}
