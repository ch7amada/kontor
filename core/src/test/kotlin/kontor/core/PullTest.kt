package kontor.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Pull and Extraction with the fake Mailbox loaded from `.eml` fixtures. */
class PullTest {
    private val arrived = Instant.parse("2026-03-13T09:15:00Z")
    private val label = "Sparkasse"

    private fun TestKontor.giro() = service.accounts().single { it.name == "Giro" }

    private fun TestKontor.rule(
        type: SelectorType = SelectorType.LABEL,
        selector: String = label,
        accountId: Long? = null,
        start: LocalDate = LocalDate(2026, 3, 1),
    ): ImportRule = service.createImportRule(ImportRuleRequest(type, selector, accountId ?: giro().id, start))

    private fun TestKontor.booked() = service.transactions().sortedBy { it.id }.map { it.merchant to it.amountCents }

    @Test
    fun oneLineEmailBecomesOneTransactionOnTheRulesAccount() = kontorTest {
        val giro = giro()
        rule(accountId = giro.id)
        mailbox.add("netto-single", arrived, labels = setOf(label))

        val result = service.pull()

        assertEquals(PullResult(newEmails = 1, transactions = 1), result)
        val tx = service.transactions().single()
        assertEquals("Markt Beispiel", tx.merchant)
        assertEquals(-2347, tx.amountCents)
        assertEquals(Direction.OUT, tx.direction)
        assertEquals(giro.id, tx.accountId)
        assertEquals(Origin.EMAIL, tx.origin)
    }

    @Test
    fun theTransactionIsDatedTheDayTheEmailArrivedInBerlin() = kontorTest {
        rule()
        mailbox.add("netto-single", Instant.parse("2026-03-13T23:30:00Z"), labels = setOf(label))

        service.pull()

        assertEquals(LocalDate(2026, 3, 14), service.transactions().single().date)
    }

    @Test
    fun everyLineOfAnEmailBecomesItsOwnTransaction() = kontorTest {
        rule()
        mailbox.add("multi-line", arrived, labels = setOf(label))

        val result = service.pull()

        assertEquals(PullResult(newEmails = 1, transactions = 3), result)
        assertEquals(
            listOf("Markt Beispiel" to -890L, "Bäckerei Muster" to -315L, "Erstattung Versand GmbH" to 1200L),
            booked(),
        )
        assertEquals(listOf(Direction.OUT, Direction.OUT, Direction.IN), service.transactions().sortedBy { it.id }.map { it.direction })
    }

    @Test
    fun germanAmountsParseToExactSignedCents() = kontorTest {
        rule()
        mailbox.add("thousands", arrived, labels = setOf(label))
        mailbox.add("income", arrived, labels = setOf(label))

        service.pull()

        assertEquals(
            setOf("Möbelhaus Beispiel" to -123_456L, "Muster Arbeitgeber GmbH" to 245_000L),
            booked().toSet(),
        )
    }

    @Test
    fun theTextPartOfAQuotedPrintableMultipartEmailIsRead() = kontorTest {
        rule()
        mailbox.add("multipart-qp", arrived, labels = setOf(label))

        service.pull()

        assertEquals(listOf("Café Beispiel" to -450L), booked())
    }

    @Test
    fun repeatedPullsImportAnEmailOnce() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))

        assertEquals(1, service.pull().newEmails)
        assertEquals(PullResult(), service.pull())
        assertEquals(PullResult(), service.pull())
        assertEquals(1, service.transactions().size)
    }

    @Test
    fun overlappingRulesImportAnEmailOnceOnTheFirstRulesAccount() = kontorTest {
        val giro = giro()
        val bargeld = service.accounts().single { it.name == "Bargeld" }
        rule(SelectorType.LABEL, label, giro.id)
        rule(SelectorType.SENDER, "Kontowecker@Sparkasse.de", bargeld.id)
        mailbox.add("netto-single", arrived, labels = setOf(label))

        val result = service.pull()

        assertEquals(PullResult(newEmails = 1, transactions = 1), result)
        assertEquals(giro.id, service.transactions().single().accountId)
    }

    @Test
    fun concurrentPullsNeverImportTheSameEmailTwice() = kontorTest {
        rule()
        rule(SelectorType.SENDER, "kontowecker@sparkasse.de")
        mailbox.add("netto-single", arrived, labels = setOf(label))
        mailbox.add("multi-line", arrived, labels = setOf(label))
        mailbox.listDelayMillis = 50

        val results = coroutineScope {
            (1..4).map { async(Dispatchers.Default) { service.pull() } }.awaitAll()
        }

        assertEquals(2, results.sumOf { it.newEmails })
        assertEquals(4, results.sumOf { it.transactions })
        assertEquals(4, service.transactions().size)
    }

    @Test
    fun deletingARuleKeepsItsTransactionsAndItsEmailsAreNotImportedAgain() = kontorTest {
        val first = rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))
        service.pull()

        service.deleteImportRule(first.id)
        assertEquals(1, service.transactions().size)

        rule()
        assertEquals(PullResult(), service.pull())
        assertEquals(1, service.transactions().size)
    }

    @Test
    fun emailWithoutDkimPassForTheBanksDomainIsSkippedNotImportedNotLabelled() = kontorTest {
        rule()
        val none = mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = emptySet())
        val forged = mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = setOf("evil.example"))

        val result = service.pull()

        assertEquals(PullResult(skippedDkim = 2), result)
        assertEquals(emptyList(), service.transactions())
        assertEquals(setOf(label), mailbox.labelsOf(none))
        assertEquals(setOf(label), mailbox.labelsOf(forged))
    }

    @Test
    fun onlyEmailsThatPassDkimForTheBanksDomainAreImported() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = setOf("sparkasse.de", "gmail.com"))
        mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = setOf("SPARKASSE.DE"))
        mailbox.add("income", arrived, labels = setOf(label), dkimPass = setOf("gmail.com"))

        val result = service.pull()

        assertEquals(PullResult(newEmails = 2, transactions = 4, skippedDkim = 1), result)
    }

    @Test
    fun aDkimPassForASubdomainOfTheBanksDomainCountsButALookalikeDomainDoesNot() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = setOf("kontowecker.sparkasse.de"))
        mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = setOf("evilsparkasse.de"))

        assertEquals(PullResult(newEmails = 1, transactions = 1, skippedDkim = 1), service.pull())
    }

    @Test
    fun theBanksDomainIsConfigurable() = kontorTest(bankDomain = "example-bank.de") {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = setOf("example-bank.de"))
        mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = setOf("sparkasse.de"))

        assertEquals(PullResult(newEmails = 1, transactions = 1, skippedDkim = 1), service.pull())
    }

    @Test
    fun theStatusShowsWhatTheLastPullSkippedForDkim() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = setOf("evil.example", "gmail.com"))
        mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = emptySet())

        service.pull()

        val status = service.status().mailbox
        assertEquals(2, status.lastSkippedDkim)
        assertEquals(listOf("evil.example", "gmail.com"), status.lastSkippedDomains)
    }

    @Test
    fun processedEmailsGetTheImportedLabelAndKeepTheirOthers() = kontorTest {
        rule()
        val ok = mailbox.add("netto-single", arrived, labels = setOf(label, "Wichtig"))
        val unreadable = mailbox.add("missing-saldo", arrived, labels = setOf(label, "Sonstiges"))

        service.pull()

        assertEquals(setOf(label, "Wichtig", "Kontor/Imported"), mailbox.labelsOf(ok))
        assertEquals(setOf(label, "Sonstiges", "Kontor/Imported"), mailbox.labelsOf(unreadable))
    }

    @Test
    fun aNewRuleBackfillsOnlyEmailsOnOrAfterItsStartDate() = kontorTest {
        rule(start = LocalDate(2026, 3, 10))
        mailbox.add("netto-single", Instant.parse("2026-03-09T22:00:00Z"), labels = setOf(label))
        mailbox.add("multi-line", Instant.parse("2026-03-09T23:00:00Z"), labels = setOf(label))
        mailbox.add("income", Instant.parse("2026-03-12T10:00:00Z"), labels = setOf(label))

        val result = service.pull()

        assertEquals(PullResult(newEmails = 2, transactions = 4), result)
        assertEquals(setOf(LocalDate(2026, 3, 10), LocalDate(2026, 3, 12)), service.transactions().map { it.date }.toSet())
    }

    @Test
    fun movingTheStartDateBackBackfillsTheOlderEmailsOnTheNextPull() = kontorTest {
        val rule = rule(start = LocalDate(2026, 3, 10))
        mailbox.add("netto-single", Instant.parse("2026-03-05T10:00:00Z"), labels = setOf(label))
        mailbox.add("income", Instant.parse("2026-03-12T10:00:00Z"), labels = setOf(label))
        assertEquals(1, service.pull().newEmails)

        service.updateImportRule(rule.id, ImportRuleRequest(rule.selectorType, rule.selector, rule.accountId, LocalDate(2026, 3, 1)))

        assertEquals(PullResult(newEmails = 1, transactions = 1), service.pull())
        assertEquals(2, service.transactions().size)
    }

    @Test
    fun aSenderRuleImportsEmailsFromThatSenderOnly() = kontorTest {
        rule(SelectorType.SENDER, "kontowecker@sparkasse.de")
        mailbox.add("netto-single", arrived)
        mailbox.add("income", arrived, from = "someone@else.example")

        val result = service.pull()

        assertEquals(PullResult(newEmails = 1, transactions = 1), result)
        assertEquals("Markt Beispiel", service.transactions().single().merchant)
    }

    @Test
    fun anEmailWithAnUnreadableLineCreatesNoTransactionsAtAll() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))

        val result = service.pull()

        assertEquals(PullResult(newEmails = 1, unreadable = 1), result)
        assertEquals(emptyList(), service.transactions())
        assertEquals(1, service.status().mailbox.reviewCount)
    }

    @Test
    fun anEmailWithoutBalanceLineIsUnreadable() = kontorTest {
        rule()
        mailbox.add("missing-saldo", arrived, labels = setOf(label))

        assertEquals(PullResult(newEmails = 1, unreadable = 1), service.pull())
        assertEquals(emptyList(), service.transactions())
    }

    @Test
    fun anEmailInAnotherFormatIsUnreadable() = kontorTest {
        rule()
        mailbox.add("not-kontowecker", arrived, labels = setOf(label))

        assertEquals(PullResult(newEmails = 1, unreadable = 1), service.pull())
        assertEquals(emptyList(), service.transactions())
    }

    @Test
    fun anUnreadableEmailDoesNotReturnOnLaterPullsAndDoesNotBlockReadableOnes() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        mailbox.add("netto-single", arrived, labels = setOf(label))

        assertEquals(PullResult(newEmails = 2, transactions = 1, unreadable = 1), service.pull())
        assertEquals(PullResult(), service.pull())
        assertEquals(1, service.transactions().size)
        assertEquals(1, service.status().mailbox.reviewCount)
    }

    @Test
    fun statusShowsLastPullAndFailuresOfTheMailbox() = kontorTest {
        rule()
        assertEquals(MailboxStatus(configured = true), service.status().mailbox)

        service.pull()
        assertEquals(MailboxStatus(configured = true, lastPullAt = clock.now), service.status().mailbox)

        clock.now = Instant.parse("2026-03-14T10:00:00Z")
        mailbox.failure = IllegalStateException("IMAP login failed")
        assertEquals(PullResult(), service.pull())
        val failed = service.status().mailbox
        assertEquals(clock.now, failed.lastPullAt)
        assertTrue("IMAP login failed" in failed.lastError.orEmpty())

        mailbox.failure = null
        service.pull()
        assertNull(service.status().mailbox.lastError)
    }

    @Test
    fun pullFailsWhileNoMailboxIsConfigured() = kontorTest(withMailbox = false) {
        assertEquals(MailboxStatus(configured = false), service.status().mailbox)
        val ex = try {
            service.pull()
            null
        } catch (e: KontorException) {
            e
        }
        assertEquals(KontorErrorKind.UNCONFIGURED, ex?.kind)
    }
}
