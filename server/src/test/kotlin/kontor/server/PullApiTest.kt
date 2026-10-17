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
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import kontor.shared.AccountDto
import kontor.shared.Direction
import kontor.shared.MailboxStatusDto
import kontor.shared.ImportRuleDto
import kontor.shared.ImportRuleRequest
import kontor.shared.Origin
import kontor.shared.PullResultDto
import kontor.shared.SelectorType
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import java.nio.file.Files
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

    // --- never twice -------------------------------------------------------------------------------------------

    @Test
    fun repeatedPullsImportAnEmailOnce() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))

        assertEquals(1, pull().newEmails)
        assertEquals(PullResultDto(), pull())
        assertEquals(PullResultDto(), pull())

        assertEquals(1, transactions().size)
    }

    @Test
    fun overlappingRulesImportAnEmailOnceOnTheFirstRulesAccount() = kontorTest {
        val giro = giro()
        val bargeld = accounts().single { it.name == "Bargeld" }
        rule(SelectorType.LABEL, label, giro.id)
        rule(SelectorType.SENDER, "Kontowecker@Sparkasse.de", bargeld.id)
        mailbox.add("netto-single", arrived, labels = setOf(label))

        val result = pull()

        assertEquals(PullResultDto(newEmails = 1, transactions = 1), result)
        assertEquals(giro.id, transactions().single().accountId)
    }

    @Test
    fun concurrentPullsNeverImportTheSameEmailTwice() = kontorTest {
        rule()
        rule(SelectorType.SENDER, "kontowecker@sparkasse.de")
        mailbox.add("netto-single", arrived, labels = setOf(label))
        mailbox.add("multi-line", arrived, labels = setOf(label))
        mailbox.listDelayMillis = 50

        val results = coroutineScope {
            (1..4).map { async(Dispatchers.Default) { pull() } }.awaitAll()
        }

        assertEquals(2, results.sumOf { it.newEmails })
        assertEquals(4, results.sumOf { it.transactions })
        assertEquals(4, transactions().size)
    }

    @Test
    fun deletingARuleKeepsItsTransactionsAndItsEmailsAreNotImportedAgain() = kontorTest {
        val first = rule()
        mailbox.add("netto-single", arrived, labels = setOf(label))
        pull()

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/import-rules/${first.id}").status)
        assertEquals(1, transactions().size)

        rule()
        assertEquals(PullResultDto(), pull())
        assertEquals(1, transactions().size)
    }

    // --- DKIM --------------------------------------------------------------------------------------------------

    @Test
    fun emailWithoutDkimPassForTheBanksDomainIsSkippedNotImportedNotLabelled() = kontorTest {
        rule()
        val none = mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = emptySet())
        val forged = mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = setOf("evil.example"))

        val result = pull()

        assertEquals(PullResultDto(skippedDkim = 2), result)
        assertEquals(emptyList(), transactions())
        assertEquals(setOf(label), mailbox.labelsOf(none))
        assertEquals(setOf(label), mailbox.labelsOf(forged))
    }

    @Test
    fun onlyEmailsThatPassDkimForTheBanksDomainAreImported() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = setOf("sparkasse.de", "gmail.com"))
        mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = setOf("SPARKASSE.DE"))
        mailbox.add("income", arrived, labels = setOf(label), dkimPass = setOf("gmail.com"))

        val result = pull()

        assertEquals(PullResultDto(newEmails = 2, transactions = 4, skippedDkim = 1), result)
    }

    @Test
    fun aDkimPassForASubdomainOfTheBanksDomainCountsButALookalikeDomainDoesNot() = kontorTest {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = setOf("kontowecker.sparkasse.de"))
        mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = setOf("evilsparkasse.de"))

        assertEquals(PullResultDto(newEmails = 1, transactions = 1, skippedDkim = 1), pull())
    }

    @Test
    fun theBanksDomainIsConfigurable() = kontorTest(bankDomain = "example-bank.de") {
        rule()
        mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = setOf("example-bank.de"))
        mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = setOf("sparkasse.de"))

        assertEquals(PullResultDto(newEmails = 1, transactions = 1, skippedDkim = 1), pull())
    }

    @Test
    fun theStatusShowsWhatTheLastScheduledPullSkippedForDkim() {
        val clock = TestClock(Instant.parse("2026-03-14T09:30:00Z"))
        kontorTest(clock, PullSchedule(interval = 15.minutes, pollInterval = 5.milliseconds)) {
            rule()
            await("the startup Pull") { status().mailbox.lastPullAt == clock.now }
            mailbox.add("netto-single", arrived, labels = setOf(label), dkimPass = setOf("evil.example", "gmail.com"))
            mailbox.add("multi-line", arrived, labels = setOf(label), dkimPass = emptySet())

            clock.now = Instant.parse("2026-03-14T09:45:00Z")
            await("the scheduled Pull") { status().mailbox.lastPullAt == clock.now }

            val mailbox = status().mailbox
            assertEquals(2, mailbox.lastSkippedDkim)
            assertEquals(listOf("evil.example", "gmail.com"), mailbox.lastSkippedDomains)
        }
    }

    // --- labels ------------------------------------------------------------------------------------------------

    @Test
    fun processedEmailsGetTheImportedLabelAndKeepTheirOthers() = kontorTest {
        rule()
        val ok = mailbox.add("netto-single", arrived, labels = setOf(label, "Wichtig"))
        val unreadable = mailbox.add("missing-saldo", arrived, labels = setOf(label, "Sonstiges"))

        pull()

        assertEquals(setOf(label, "Wichtig", "Kontor/Imported"), mailbox.labelsOf(ok))
        assertEquals(setOf(label, "Sonstiges", "Kontor/Imported"), mailbox.labelsOf(unreadable))
    }

    // --- rules and Backfill ------------------------------------------------------------------------------------

    @Test
    fun aNewRuleBackfillsOnlyEmailsOnOrAfterItsStartDate() = kontorTest {
        rule(start = LocalDate(2026, 3, 10))
        mailbox.add("netto-single", Instant.parse("2026-03-09T22:00:00Z"), labels = setOf(label)) // 23:00 on the 9th in Berlin
        mailbox.add("multi-line", Instant.parse("2026-03-09T23:00:00Z"), labels = setOf(label)) // 00:00 on the 10th
        mailbox.add("income", Instant.parse("2026-03-12T10:00:00Z"), labels = setOf(label))

        val result = pull()

        assertEquals(PullResultDto(newEmails = 2, transactions = 4), result)
        assertEquals(setOf(LocalDate(2026, 3, 10), LocalDate(2026, 3, 12)), transactions().map { it.date }.toSet())
    }

    @Test
    fun movingTheStartDateBackBackfillsTheOlderEmailsOnTheNextPull() = kontorTest {
        val rule = rule(start = LocalDate(2026, 3, 10))
        mailbox.add("netto-single", Instant.parse("2026-03-05T10:00:00Z"), labels = setOf(label))
        mailbox.add("income", Instant.parse("2026-03-12T10:00:00Z"), labels = setOf(label))
        assertEquals(1, pull().newEmails)

        client.put("/api/import-rules/${rule.id}") {
            contentType(ContentType.Application.Json)
            setBody(ImportRuleRequest(rule.selectorType, rule.selector, rule.accountId, LocalDate(2026, 3, 1)))
        }

        assertEquals(PullResultDto(newEmails = 1, transactions = 1), pull())
        assertEquals(2, transactions().size)
    }

    @Test
    fun aSenderRuleImportsEmailsFromThatSenderOnly() = kontorTest {
        rule(SelectorType.SENDER, "kontowecker@sparkasse.de")
        mailbox.add("netto-single", arrived)
        mailbox.add("income", arrived, from = "someone@else.example")

        val result = pull()

        assertEquals(PullResultDto(newEmails = 1, transactions = 1), result)
        assertEquals("Markt Beispiel", transactions().single().merchant)
    }

    // --- unreadable --------------------------------------------------------------------------------------------

    @Test
    fun anEmailWithAnUnreadableLineCreatesNoTransactionsAtAll() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))

        val result = pull()

        assertEquals(PullResultDto(newEmails = 1, unreadable = 1), result)
        assertEquals(emptyList(), transactions())
        assertEquals(1, status().mailbox.reviewCount)
    }

    @Test
    fun anEmailWithoutBalanceLineIsUnreadable() = kontorTest {
        rule()
        mailbox.add("missing-saldo", arrived, labels = setOf(label))

        assertEquals(PullResultDto(newEmails = 1, unreadable = 1), pull())
        assertEquals(emptyList(), transactions())
    }

    @Test
    fun anEmailInAnotherFormatIsUnreadable() = kontorTest {
        rule()
        mailbox.add("not-kontowecker", arrived, labels = setOf(label))

        assertEquals(PullResultDto(newEmails = 1, unreadable = 1), pull())
        assertEquals(emptyList(), transactions())
    }

    @Test
    fun anUnreadableEmailDoesNotReturnOnLaterPullsAndDoesNotBlockReadableOnes() = kontorTest {
        rule()
        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        mailbox.add("netto-single", arrived, labels = setOf(label))

        assertEquals(PullResultDto(newEmails = 2, transactions = 1, unreadable = 1), pull())
        assertEquals(PullResultDto(), pull())
        assertEquals(1, transactions().size)
        assertEquals(1, status().mailbox.reviewCount)
    }

    // --- schedule, status --------------------------------------------------------------------------------------

    private suspend fun await(what: String, until: suspend () -> Boolean) {
        repeat(600) {
            if (until()) return
            delay(10.milliseconds)
        }
        throw AssertionError("Timed out waiting for: $what")
    }

    @Test
    fun theServerPullsOnItsOwnEveryFifteenMinutes() {
        val clock = TestClock(Instant.parse("2026-03-14T09:30:00Z"))
        kontorTest(clock, PullSchedule(interval = 15.minutes, pollInterval = 5.milliseconds)) {
            rule()
            await("the startup Pull") { status().mailbox.lastPullAt == clock.now }
            mailbox.add("netto-single", arrived, labels = setOf(label))

            clock.now = Instant.parse("2026-03-14T09:44:00Z")
            delay(150.milliseconds)
            assertEquals(emptyList(), transactions())

            clock.now = Instant.parse("2026-03-14T09:45:00Z")
            await("the scheduled Pull") { transactions().size == 1 }
            await("its status") { status().mailbox.lastPullAt == clock.now }
        }
    }

    @Test
    fun statusShowsLastPullAndFailuresOfTheMailbox() = kontorTest {
        rule()
        assertEquals(MailboxStatusDto(configured = true), status().mailbox)

        pull()
        assertEquals(MailboxStatusDto(configured = true, lastPullAt = clock.now), status().mailbox)

        clock.now = Instant.parse("2026-03-14T10:00:00Z")
        mailbox.failure = IllegalStateException("IMAP login failed")
        assertEquals(PullResultDto(), pull())
        val failed = status().mailbox
        assertEquals(clock.now, failed.lastPullAt)
        assertTrue("IMAP login failed" in failed.lastError.orEmpty())

        mailbox.failure = null
        pull()
        assertNull(status().mailbox.lastError)
    }

    @Test
    fun pullAnswers503WhileNoMailboxIsConfigured() {
        val dbFile = Files.createTempFile("kontor-test", ".db")
        try {
            testApplication {
                application { kontorModule(openDatabase(dbFile.toString())) }
                val client = createClient { install(ContentNegotiation) { json() } }
                assertEquals(HttpStatusCode.ServiceUnavailable, client.post("/api/pull").status)
                assertEquals(MailboxStatusDto(configured = false), client.get("/api/status").body<StatusDto>().mailbox)
            }
        } finally {
            Files.deleteIfExists(dbFile)
        }
    }
}
