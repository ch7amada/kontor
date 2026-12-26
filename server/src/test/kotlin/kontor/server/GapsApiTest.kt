package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.GapDto
import kontor.shared.GapState
import kontor.shared.ImportRuleRequest
import kontor.shared.OverviewDto
import kontor.shared.PullResultDto
import kontor.shared.ResolveEmailRequest
import kontor.shared.ResolveTransactionRequest
import kontor.shared.ReviewEmailDto
import kontor.shared.SelectorType
import kontor.shared.TransactionDto
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Balance and Gap check through the HTTP API, with the fake Mailbox. The `saldo-N` fixtures form a consistent
 * Giro sequence: 500,00 (after -20,00) -> 490,00 (-10,00) -> 485,00 (-5,00) -> 585,00 (+100,00).
 */
class GapsApiTest {
    private val label = "Sparkasse"
    private val day1 = Instant.parse("2026-03-10T09:00:00Z")
    private val day2 = Instant.parse("2026-03-11T09:00:00Z")
    private val day3 = Instant.parse("2026-03-12T09:00:00Z")
    private val day4 = Instant.parse("2026-03-13T09:00:00Z")

    private suspend fun TestKontor.accounts(): List<AccountDto> = client.get("/api/accounts").body()
    private suspend fun TestKontor.giro() = accounts().single { it.name == "Giro" }
    private suspend fun TestKontor.overview(): OverviewDto = client.get("/api/overview").body()
    private suspend fun TestKontor.gaps(): List<GapDto> = client.get("/api/gaps").body()

    private suspend fun TestKontor.pullFrom(vararg mails: Pair<String, Instant>) {
        val giro = giro()
        client.post("/api/import-rules") {
            contentType(ContentType.Application.Json)
            setBody(ImportRuleRequest(SelectorType.LABEL, label, giro.id, LocalDate(2026, 3, 1)))
        }
        mails.forEach { (fixture, at) -> mailbox.add(fixture, at, labels = setOf(label)) }
        val result: PullResultDto = client.post("/api/pull").body()
        assertEquals(mails.size, result.newEmails)
        assertEquals(0, result.unreadable)
    }

    private suspend fun TestKontor.pull(vararg mails: Pair<String, Instant>) {
        mails.forEach { (fixture, at) -> mailbox.add(fixture, at, labels = setOf(label)) }
        assertEquals(HttpStatusCode.OK, client.post("/api/pull").status)
    }

    private suspend fun TestKontor.createManual(
        accountId: Long,
        cents: Long,
        direction: Direction = Direction.OUT,
        date: LocalDate = LocalDate(2026, 3, 11),
    ) = client.post("/api/transactions") {
        contentType(ContentType.Application.Json)
        setBody(CreateTransactionRequest(accountId, date, cents, direction, "Nachtrag"))
    }

    @Test
    fun theLatestGiroBalanceIsRecordedAndANeatSequenceCreatesNoGap() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-2" to day2, "saldo-3" to day3)

        val overview = overview()
        val giro = overview.balances.single { it.name == "Giro" }
        assertEquals(48_500L, giro.balanceCents)
        assertEquals(LocalDate(2026, 3, 12), giro.asOf)
        assertEquals(null, overview.balances.single { it.name == "Bargeld" }.balanceCents)
        assertEquals(emptyList(), overview.openGaps)
        assertEquals(emptyList(), gaps())
    }

    @Test
    fun theFirstEmailOfAnAccountOnlySetsTheStartingBalance() = kontorTest {
        // Its Balance (500,00) says nothing about what came before it.
        pullFrom("saldo-1" to day1)

        assertEquals(50_000L, overview().balances.single { it.name == "Giro" }.balanceCents)
        assertEquals(emptyList(), gaps())
    }

    @Test
    fun aMissingEmailRecordsAGapWithTheMissingAmountAndDateRange() = kontorTest {
        // saldo-2 (-10,00) never arrives: 500,00 - 5,00 would be 495,00, but the bank says 485,00.
        pullFrom("saldo-1" to day1, "saldo-3" to day3)

        val gap = gaps().single()
        assertEquals(-1_000L, gap.missingCents)
        assertEquals(LocalDate(2026, 3, 10), gap.fromDate)
        assertEquals(LocalDate(2026, 3, 12), gap.toDate)
        assertEquals(GapState.OPEN, gap.state)
        assertEquals(giro().id, gap.accountId)
        assertEquals(listOf(gap), overview().openGaps)
        assertEquals(48_500L, overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun anUnseenIncomingTransactionGivesAPositiveMissingAmount() = kontorTest {
        // After saldo-1 (500,00) the income email (+2.450,00) should report 2.950,00; it reports 3.062,40, so +112,40 is unseen.
        pullFrom("saldo-1" to day1, "income" to day2)

        assertEquals(11_240L, gaps().single().missingCents)
    }

    @Test
    fun aGapIsNotRecordedTwiceByLaterPulls() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        pull()
        pull("saldo-4" to day4)

        assertEquals(1, gaps().size)
    }

    // --- filling and acknowledging ------------------------------------------------------------------------------

    @Test
    fun aManualGiroTransactionForTheMissingAmountFillsTheGap() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        val giro = giro()

        assertEquals(HttpStatusCode.Created, createManual(giro.id, 1_000, Direction.OUT).status)

        val gap = gaps().single()
        assertEquals(GapState.FILLED, gap.state)
        assertNotNull(gap.resolvedAt)
        assertEquals(emptyList(), overview().openGaps)
    }

    @Test
    fun aManualTransactionOfAnotherAmountOrOnAnotherAccountLeavesTheGapOpen() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        val bargeld = accounts().single { it.name == "Bargeld" }

        createManual(giro().id, 999, Direction.OUT)
        createManual(giro().id, 1_000, Direction.IN) // right amount, wrong sign
        createManual(bargeld.id, 1_000, Direction.OUT)

        assertEquals(GapState.OPEN, gaps().single().state)
    }

    @Test
    fun anIncomingGapIsFilledByAnIncomingTransaction() = kontorTest {
        pullFrom("saldo-1" to day1, "income" to day2)

        createManual(giro().id, 11_240, Direction.IN)

        assertEquals(GapState.FILLED, gaps().single().state)
    }

    @Test
    fun acknowledgingRemovesTheWarningButKeepsARecord() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        val open = gaps().single()

        val response = client.post("/api/gaps/${open.id}/acknowledge")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(GapState.ACKNOWLEDGED, response.body<GapDto>().state)
        assertEquals(emptyList(), overview().openGaps)
        val kept = gaps().single()
        assertEquals(open.id, kept.id)
        assertEquals(GapState.ACKNOWLEDGED, kept.state)
        assertEquals(open.missingCents, kept.missingCents)
        assertNotNull(kept.resolvedAt)
        assertEquals(listOf(kept), client.get("/api/gaps?state=ACKNOWLEDGED").body<List<GapDto>>())
        assertEquals(emptyList(), client.get("/api/gaps?state=OPEN").body<List<GapDto>>())
    }

    @Test
    fun anAcknowledgedGapIsNotFilledByALaterMatchingTransaction() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        client.post("/api/gaps/${gaps().single().id}/acknowledge")

        createManual(giro().id, 1_000, Direction.OUT)

        assertEquals(GapState.ACKNOWLEDGED, gaps().single().state)
    }

    @Test
    fun acknowledgingAFilledOrUnknownGapIsRefused() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        createManual(giro().id, 1_000, Direction.OUT)

        assertEquals(HttpStatusCode.Conflict, client.post("/api/gaps/${gaps().single().id}/acknowledge").status)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/gaps/999/acknowledge").status)
        assertEquals(GapState.FILLED, gaps().single().state)
    }

    // --- emails that arrive out of order ------------------------------------------------------------------------

    @Test
    fun emailsDeliveredOutOfOrderAreCheckedInReceivedOrder() = kontorTest {
        // One Pull sees them in any order the Mailbox lists them; the check follows the received date.
        pullFrom("saldo-3" to day3, "saldo-1" to day1, "saldo-2" to day2)

        assertEquals(emptyList(), gaps())
        assertEquals(48_500L, overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun aLateEmailThatClosesAnOpenGapRemovesIt() = kontorTest {
        // Pull 1 misses saldo-2, so saldo-3 looks like a Gap of -10,00 ...
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        assertEquals(-1_000L, gaps().single().missingCents)

        // ... Pull 2 delivers saldo-2 (received day 2, i.e. before saldo-3): the Gap was only a late delivery.
        pull("saldo-2" to day2)

        assertEquals(emptyList(), gaps())
        assertEquals(emptyList(), overview().openGaps)
        // The latest Balance is still the one of the newest email, not of the one delivered last.
        assertEquals(48_500L, overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun aLateEmailCanLeaveARemainingGapWithANarrowerRange() = kontorTest {
        // saldo-1, saldo-4 only: 500 + 100 != 585 -> Gap -15,00 over 10.-13.03. saldo-3 (485,00 after -5,00) arrives late
        // for the 12th. Then 485 -> 585 is consistent, but saldo-3 itself is checked against saldo-1: gap of -10,00.
        pullFrom("saldo-1" to day1, "saldo-4" to day4)
        assertEquals(-1_500L, gaps().single().missingCents)

        pull("saldo-3" to day3)

        val gap = gaps().single()
        assertEquals(-1_000L, gap.missingCents)
        assertEquals(LocalDate(2026, 3, 10), gap.fromDate)
        assertEquals(LocalDate(2026, 3, 12), gap.toDate)
    }

    @Test
    fun aDeletedImportedTransactionDoesNotRaiseAGapWhenItsEmailIsCheckedAgain() = kontorTest {
        // saldo-3 (-5,00 -> 485,00) is checked against saldo-1: Gap -10,00. Its imported Transaction is then deleted.
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        val imported = client.get("/api/transactions").body<List<TransactionDto>>().single { it.amountCents == -500L }
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/transactions/${imported.id}").status)

        // saldo-2 (490,00) arrives late, so saldo-3 is checked again: the bank still reported its -5,00 Transaction.
        pull("saldo-2" to day2)

        assertEquals(emptyList(), gaps())
    }

    @Test
    fun aLateEmailDoesNotReopenAnAcknowledgedGap() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-4" to day4)
        val acknowledged: GapDto = client.post("/api/gaps/${gaps().single().id}/acknowledge").body()

        pull("saldo-3" to day3)

        assertTrue(gaps().any { it.id == acknowledged.id && it.state == GapState.ACKNOWLEDGED })
        assertEquals(emptyList(), overview().openGaps.filter { it.id == acknowledged.id })
    }

    @Test
    fun emailsReceivedInWrongOrderChainByBalanceAndKeepTheLatestKontostand() = kontorTest {
        // saldo-3 (490->485) arrives in the mailbox BEFORE saldo-2 (500->490), so saldo-2 has a LATER receivedAt.
        pullFrom("saldo-1" to day1, "saldo-3" to day2, "saldo-2" to day3)

        assertEquals(emptyList(), gaps())
        assertEquals(emptyList(), overview().openGaps)
        val giro = overview().balances.single { it.name == "Giro" }
        assertEquals(48_500L, giro.balanceCents)
        assertEquals(LocalDate(2026, 3, 11), giro.asOf)
    }

    @Test
    fun aLateEmailArrivingWithANewerTimestampClearsTheOpenGapAndKeepsTheRealBalance() = kontorTest {
        // Pull 1 gets saldo-1 (500) and saldo-3 (485) -> open Gap of -10,00.
        pullFrom("saldo-1" to day1, "saldo-3" to day2)
        assertEquals(-1_000L, gaps().single().missingCents)

        // Pull 2 delivers saldo-2 (490), which arrived late in the mailbox AFTER saldo-3.
        pull("saldo-2" to day4)

        assertEquals(emptyList(), gaps())
        assertEquals(emptyList(), overview().openGaps)
        assertEquals(48_500L, overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun aShuffledBatchWithIdenticalOrScrambledTimestampsChainsCleanly() = kontorTest {
        // saldo-4 (+100->585), saldo-2 (-10->490), saldo-3 (-5->485) all arrive scrambled after saldo-1.
        pullFrom(
            "saldo-1" to day1,
            "saldo-4" to day2,
            "saldo-2" to day2,
            "saldo-3" to day3,
        )

        assertEquals(emptyList(), gaps())
        assertEquals(58_500L, overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun outOfOrderEmailsAfterAGenuineGapLeaveOnlyTheRealGap() = kontorTest {
        // saldo-2 (-10) is truly missing; saldo-4 arrives before saldo-3.
        pullFrom("saldo-1" to day1, "saldo-4" to day2, "saldo-3" to day3)

        val gap = gaps().single()
        assertEquals(-1_000L, gap.missingCents)
        assertEquals(GapState.OPEN, gap.state)
        assertEquals(58_500L, overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun orderBalanceStepsHandlesCyclesSelfLoopsAndCoincidentalBalanceMatches() {
        fun step(id: Long, at: String, balance: Long, booked: Long) = BalanceStep(
            emailId = id,
            receivedAt = Instant.parse(at),
            date = LocalDate.parse(at.substringBefore('T')),
            balance = balance,
            booked = booked,
        )

        // Cycle returning to 500 with an out-of-order leg: E1(520->500), E3(490->500), E4(500->480), E2(500->490).
        val cyclic = orderBalanceSteps(
            listOf(
                step(1, "2026-03-10T09:00:00Z", balance = 50_000, booked = -2_000),
                step(3, "2026-03-11T09:00:00Z", balance = 50_000, booked = 1_000),
                step(4, "2026-03-12T09:00:00Z", balance = 48_000, booked = -2_000),
                step(2, "2026-03-13T09:00:00Z", balance = 49_000, booked = -1_000),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L, 4L), cyclic.map { it.emailId })

        // Self-loop (net 0 multi-line email) arriving late is spliced at its balance vertex.
        val withSelfLoop = orderBalanceSteps(
            listOf(
                step(1, "2026-03-10T09:00:00Z", balance = 50_000, booked = -2_000),
                step(2, "2026-03-11T09:00:00Z", balance = 49_000, booked = -1_000),
                step(3, "2026-03-12T09:00:00Z", balance = 50_000, booked = 0),
            ),
        )
        assertEquals(listOf(1L, 3L, 2L), withSelfLoop.map { it.emailId })

        // Coincidental balance match 19 days apart across an unrelated email must not pull Mar 20 before Mar 3.
        val coincidental = orderBalanceSteps(
            listOf(
                step(1, "2026-03-01T09:00:00Z", balance = 0, booked = -5_000),
                step(2, "2026-03-03T09:00:00Z", balance = 15_000, booked = -5_000),
                step(3, "2026-03-20T09:00:00Z", balance = 10_000, booked = 10_000),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L), coincidental.map { it.emailId })

        // Genuine 15-day quiet period followed by an out-of-order pair still chains cleanly.
        val quietThenSwapped = orderBalanceSteps(
            listOf(
                step(1, "2026-03-01T09:00:00Z", balance = 50_000, booked = -2_000),
                step(3, "2026-03-16T09:00:00Z", balance = 48_500, booked = -500),
                step(2, "2026-03-16T09:05:00Z", balance = 49_000, booked = -1_000),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L), quietThenSwapped.map { it.emailId })
    }

    // --- Transactions entered in Prüfen ------------------------------------------------------------------------

    /** Resolves the one email waiting in Review into a single Transaction of [cents] on [accountId] (default Giro). */
    private suspend fun TestKontor.resolveReview(cents: Long, direction: Direction = Direction.OUT, accountId: Long? = null) {
        val email = client.get("/api/review/emails").body<List<ReviewEmailDto>>().single()
        val response = client.post("/api/review/emails/${email.id}/transactions") {
            contentType(ContentType.Application.Json)
            setBody(ResolveEmailRequest(accountId ?: giro().id, listOf(ResolveTransactionRequest(LocalDate(2026, 3, 11), cents, direction, "Bäckerei Muster"))))
        }
        assertEquals(HttpStatusCode.Created, response.status)
    }

    @Test
    fun transactionsEnteredForAnUnreadableEmailCountTowardsTheNextBalance() = kontorTest {
        // The unreadable email of the 11th stands for saldo-2's -10,00; the owner enters it in Prüfen.
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2)
        resolveReview(1_000)

        pull("saldo-3" to day3)

        assertEquals(emptyList(), gaps())
    }

    @Test
    fun resolvingAnUnreadableEmailRechecksTheNextBalanceAndDropsTheGapItExplains() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)
        assertEquals(-1_000L, gaps().single().missingCents)

        resolveReview(1_000)

        assertEquals(emptyList(), gaps())
        assertEquals(emptyList(), overview().openGaps)
    }

    @Test
    fun resolvingPartOfTheMissingAmountLeavesTheRestAsTheGap() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)

        resolveReview(400)

        val gap = gaps().single()
        assertEquals(-600L, gap.missingCents)
        assertEquals(GapState.OPEN, gap.state)
    }

    @Test
    fun resolvingOntoAnotherAccountDoesNotExplainAGiroGap() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)

        resolveReview(1_000, accountId = accounts().single { it.name == "Bargeld" }.id)

        assertEquals(-1_000L, gaps().single { it.state == GapState.OPEN }.missingCents)
    }

    @Test
    fun resolvingDoesNotTouchAnAcknowledgedGap() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)
        val acknowledged: GapDto = client.post("/api/gaps/${gaps().single().id}/acknowledge").body()

        resolveReview(1_000)

        assertEquals(listOf(acknowledged), gaps())
    }

    @Test
    fun transactionsEnteredForAnEmailAfterTheLatestBalanceCountTowardsTheKontostand() = kontorTest {
        // The bank has not reported a Balance since; the next one will include the -10,00.
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2)
        resolveReview(1_000)

        val giro = overview().balances.single { it.name == "Giro" }
        assertEquals(49_000L, giro.balanceCents)
        assertEquals(LocalDate(2026, 3, 11), giro.asOf)

        // Once it does, they are not counted twice.
        pull("saldo-3" to day3)
        assertEquals(48_500L, overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun transactionsEnteredForAnEmailBeforeTheLatestBalanceDoNotChangeTheKontostand() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)
        resolveReview(1_000)

        val giro = overview().balances.single { it.name == "Giro" }
        assertEquals(48_500L, giro.balanceCents)
        assertEquals(LocalDate(2026, 3, 12), giro.asOf)
    }

    @Test
    fun transactionsEnteredOntoAnAccountWithoutABalanceDoNotGiveItOne() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2)
        resolveReview(1_000, accountId = accounts().single { it.name == "Bargeld" }.id)

        assertEquals(null, overview().balances.single { it.name == "Bargeld" }.balanceCents)
        assertEquals(50_000L, overview().balances.single { it.name == "Giro" }.balanceCents)
    }
}
