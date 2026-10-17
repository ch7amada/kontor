package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.Direction
import kontor.shared.ImportRuleRequest
import kontor.shared.Origin
import kontor.shared.PullResultDto
import kontor.shared.ResolveEmailRequest
import kontor.shared.ResolveTransactionRequest
import kontor.shared.ReviewEmailDto
import kontor.shared.SelectorType
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Review (Prüfen): unreadable Transaction Emails, resolved by hand or Dismissed, through the HTTP API and the fake Mailbox. */
class ReviewApiTest {
    private val arrived = Instant.parse("2026-03-13T09:15:00Z")
    private val label = "Sparkasse"

    private suspend fun TestKontor.accounts(): List<AccountDto> = client.get("/api/accounts").body()
    private suspend fun TestKontor.giro() = accounts().single { it.name == "Giro" }
    private suspend fun TestKontor.bargeld() = accounts().single { it.name == "Bargeld" }
    private suspend fun TestKontor.transactions(): List<TransactionDto> = client.get("/api/transactions").body()
    private suspend fun TestKontor.reviewCount() = client.get("/api/status").body<StatusDto>().mailbox.reviewCount
    private suspend fun TestKontor.review(): List<ReviewEmailDto> = client.get("/api/review/emails").body()

    private suspend fun TestKontor.rule() {
        client.post("/api/import-rules") {
            contentType(ContentType.Application.Json)
            setBody(ImportRuleRequest(SelectorType.LABEL, label, giro().id, LocalDate(2026, 3, 1)))
        }
    }

    private suspend fun TestKontor.pull(): PullResultDto = client.post("/api/pull").body()

    private suspend fun TestKontor.resolve(id: Long, request: ResolveEmailRequest) =
        client.post("/api/review/emails/$id/transactions") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }

    private suspend fun TestKontor.dismiss(id: Long) = client.post("/api/review/emails/$id/dismiss")

    private fun line(merchant: String = "Tankstelle Muster", cents: Long = 4500, direction: Direction = Direction.OUT) =
        ResolveTransactionRequest(LocalDate(2026, 3, 13), cents, direction, merchant)

    @Test
    fun unreadableEmailsAppearInReviewWithTheirOriginalText() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))
        mailbox.add("unreadable-line", arrived, labels = setOf(label))

        pull()

        val email = review().single()
        assertEquals(arrived, email.receivedAt)
        assertEquals(giro().id, email.accountId)
        assertEquals("Ihr Umsatzwecker", email.subject)
        assertTrue("Tankstelle Muster: ein Betrag EUR" in email.text)
        assertTrue("Neuer Saldo: 100,00 EUR" in email.text)
        assertEquals(1, reviewCount())
    }

    @Test
    fun reviewIsEmptyWhenEverythingWasReadable() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))
        pull()
        assertEquals(emptyList(), review())
        assertEquals(0, reviewCount())
    }

    @Test
    fun resolvingCreatesManualTransactionsOnTheChosenAccountLinkedToTheEmail() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        pull()
        val email = review().single()
        val bargeld = bargeld()

        val response = resolve(
            email.id,
            ResolveEmailRequest(
                bargeld.id,
                listOf(line("Markt Beispiel", 890), line("Tankstelle Muster", 4500), line("Erstattung Versand", 1200, Direction.IN)),
            ),
        )

        assertEquals(HttpStatusCode.Created, response.status)
        val created = response.body<List<TransactionDto>>()
        assertEquals(3, created.size)
        assertEquals(created.sortedBy { it.id }, transactions().sortedBy { it.id })
        assertEquals(listOf(-890L, -4500L, 1200L), created.map { it.amountCents })
        assertEquals(listOf(Direction.OUT, Direction.OUT, Direction.IN), created.map { it.direction })
        assertTrue(created.all { it.accountId == bargeld.id && it.emailId == email.id && it.origin == Origin.MANUAL })
        assertTrue(created.all { it.date == LocalDate(2026, 3, 13) })
        assertEquals(emptyList(), review())
        assertEquals(0, reviewCount())
    }

    @Test
    fun aResolvedEmailNeverReturnsAfterLaterPulls() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        pull()
        resolve(review().single().id, ResolveEmailRequest(giro().id, listOf(line())))

        assertEquals(PullResultDto(), pull())
        assertEquals(PullResultDto(), pull())

        assertEquals(emptyList(), review())
        assertEquals(1, transactions().size)
    }

    @Test
    fun dismissingRemovesTheEmailAndItNeverReturns() = kontorTest {
        rule()
        mailbox.add("not-kontowecker", arrived, labels = setOf(label))
        mailbox.add("missing-saldo", arrived, labels = setOf(label))
        pull()
        val first = review().first()

        assertEquals(HttpStatusCode.NoContent, dismiss(first.id).status)

        assertEquals(1, review().size)
        assertNotEquals(first.id, review().single().id)
        assertEquals(1, reviewCount())
        assertEquals(PullResultDto(), pull())
        assertEquals(1, review().size)
        assertEquals(emptyList(), transactions())
    }

    @Test
    fun anEmailCanBeHandledOnlyOnce() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        mailbox.add("missing-saldo", arrived, labels = setOf(label))
        pull()
        val (a, b) = review()
        resolve(a.id, ResolveEmailRequest(giro().id, listOf(line())))
        dismiss(b.id)

        assertEquals(HttpStatusCode.Conflict, resolve(a.id, ResolveEmailRequest(giro().id, listOf(line()))).status)
        assertEquals(HttpStatusCode.Conflict, resolve(b.id, ResolveEmailRequest(giro().id, listOf(line()))).status)
        assertEquals(HttpStatusCode.Conflict, dismiss(a.id).status)
        assertEquals(HttpStatusCode.Conflict, dismiss(b.id).status)
        assertEquals(1, transactions().size)
    }

    @Test
    fun anEmailOutsideReviewCannotBeResolvedOrDismissed() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))
        pull()
        val before = transactions()

        assertEquals(HttpStatusCode.Conflict, resolve(1, ResolveEmailRequest(giro().id, listOf(line()))).status)
        assertEquals(HttpStatusCode.Conflict, dismiss(1).status)
        assertEquals(HttpStatusCode.NotFound, resolve(99, ResolveEmailRequest(giro().id, listOf(line()))).status)
        assertEquals(HttpStatusCode.NotFound, dismiss(99).status)
        assertEquals(before, transactions())
    }

    @Test
    fun invalidResolutionsCreateNothingAndKeepTheEmailInReview() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        pull()
        val id = review().single().id
        val giro = giro().id

        assertEquals(HttpStatusCode.BadRequest, resolve(id, ResolveEmailRequest(giro, emptyList())).status)
        assertEquals(HttpStatusCode.BadRequest, resolve(id, ResolveEmailRequest(giro, listOf(line(), line(cents = 0)))).status)
        assertEquals(HttpStatusCode.BadRequest, resolve(id, ResolveEmailRequest(giro, listOf(line(), line(merchant = "  ")))).status)
        assertEquals(HttpStatusCode.NotFound, resolve(id, ResolveEmailRequest(999, listOf(line()))).status)

        assertEquals(emptyList(), transactions())
        assertEquals(1, review().size)
    }
}
