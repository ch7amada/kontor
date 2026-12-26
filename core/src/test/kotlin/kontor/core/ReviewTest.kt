package kontor.core

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class ReviewTest {
    private val arrived = Instant.parse("2026-03-13T09:15:00Z")
    private val label = "Sparkasse"

    private fun TestKontor.giro() = service.accounts().single { it.name == "Giro" }
    private fun TestKontor.bargeld() = service.accounts().single { it.name == "Bargeld" }

    private fun TestKontor.rule() {
        service.createImportRule(ImportRuleRequest(SelectorType.LABEL, label, giro().id, LocalDate(2026, 3, 1)))
    }

    private fun line(merchant: String = "Tankstelle Muster", cents: Long = 4500, direction: Direction = Direction.OUT) =
        ResolveTransactionRequest(LocalDate(2026, 3, 13), cents, direction, merchant)

    @Test
    fun unreadableEmailsAppearInReviewWithTheirOriginalText() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))
        mailbox.add("unreadable-line", arrived, labels = setOf(label))

        service.pull()

        val email = service.reviewEmails().single()
        assertEquals(arrived, email.receivedAt)
        assertEquals(giro().id, email.accountId)
        assertEquals("Ihr Umsatzwecker", email.subject)
        assertTrue("Tankstelle Muster: ein Betrag EUR" in email.text)
        assertTrue("Neuer Saldo: 100,00 EUR" in email.text)
        assertEquals(1, service.reviewCount())
    }

    @Test
    fun reviewIsEmptyWhenEverythingWasReadable() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))
        service.pull()
        assertEquals(emptyList(), service.reviewEmails())
        assertEquals(0, service.reviewCount())
    }

    @Test
    fun resolvingCreatesManualTransactionsOnTheChosenAccountLinkedToTheEmail() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        service.pull()
        val email = service.reviewEmails().single()
        val bargeld = bargeld()

        val created = service.resolveEmail(
            email.id,
            ResolveEmailRequest(
                bargeld.id,
                listOf(line("Markt Beispiel", 890), line("Tankstelle Muster", 4500), line("Erstattung Versand", 1200, Direction.IN)),
            ),
        )

        assertEquals(3, created.size)
        assertEquals(created.sortedBy { it.id }, service.transactions().sortedBy { it.id })
        assertEquals(listOf(-890L, -4500L, 1200L), created.map { it.amountCents })
        assertEquals(listOf(Direction.OUT, Direction.OUT, Direction.IN), created.map { it.direction })
        assertTrue(created.all { it.accountId == bargeld.id && it.emailId == email.id && it.origin == Origin.MANUAL })
        assertTrue(created.all { it.date == LocalDate(2026, 3, 13) })
        assertEquals(emptyList(), service.reviewEmails())
        assertEquals(0, service.reviewCount())
    }

    @Test
    fun aResolvedEmailNeverReturnsAfterLaterPulls() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        service.pull()
        service.resolveEmail(service.reviewEmails().single().id, ResolveEmailRequest(giro().id, listOf(line())))

        assertEquals(PullResult(), service.pull())
        assertEquals(PullResult(), service.pull())
        assertEquals(emptyList(), service.reviewEmails())
        assertEquals(1, service.transactions().size)
    }

    @Test
    fun dismissingRemovesTheEmailAndItNeverReturns() = kontorTest {
        rule()
        mailbox.add("not-kontowecker", arrived, labels = setOf(label))
        mailbox.add("missing-saldo", arrived, labels = setOf(label))
        service.pull()
        val first = service.reviewEmails().first()

        service.dismissEmail(first.id)

        assertEquals(1, service.reviewEmails().size)
        assertNotEquals(first.id, service.reviewEmails().single().id)
        assertEquals(1, service.reviewCount())
        assertEquals(PullResult(), service.pull())
        assertEquals(1, service.reviewEmails().size)
        assertEquals(emptyList(), service.transactions())
    }

    @Test
    fun anEmailCanBeHandledOnlyOnce() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        mailbox.add("missing-saldo", arrived, labels = setOf(label))
        service.pull()
        val (a, b) = service.reviewEmails()
        service.resolveEmail(a.id, ResolveEmailRequest(giro().id, listOf(line())))
        service.dismissEmail(b.id)

        assertKontorError(KontorErrorKind.CONFLICT) { service.resolveEmail(a.id, ResolveEmailRequest(giro().id, listOf(line()))) }
        assertKontorError(KontorErrorKind.CONFLICT) { service.resolveEmail(b.id, ResolveEmailRequest(giro().id, listOf(line()))) }
        assertKontorError(KontorErrorKind.CONFLICT) { service.dismissEmail(a.id) }
        assertKontorError(KontorErrorKind.CONFLICT) { service.dismissEmail(b.id) }
        assertEquals(1, service.transactions().size)
    }

    @Test
    fun anEmailOutsideReviewCannotBeResolvedOrDismissed() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))
        service.pull()
        val before = service.transactions()

        assertKontorError(KontorErrorKind.CONFLICT) { service.resolveEmail(1, ResolveEmailRequest(giro().id, listOf(line()))) }
        assertKontorError(KontorErrorKind.CONFLICT) { service.dismissEmail(1) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.resolveEmail(99, ResolveEmailRequest(giro().id, listOf(line()))) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.dismissEmail(99) }
        assertEquals(before, service.transactions())
    }

    @Test
    fun invalidResolutionsCreateNothingAndKeepTheEmailInReview() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        service.pull()
        val id = service.reviewEmails().single().id
        val giro = giro().id

        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.resolveEmail(id, ResolveEmailRequest(giro, emptyList())) }
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.resolveEmail(id, ResolveEmailRequest(giro, listOf(line(), line(cents = 0)))) }
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.resolveEmail(id, ResolveEmailRequest(giro, listOf(line(), line(merchant = "  ")))) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.resolveEmail(id, ResolveEmailRequest(999, listOf(line()))) }

        assertEquals(emptyList(), service.transactions())
        assertEquals(1, service.reviewEmails().size)
    }
}
