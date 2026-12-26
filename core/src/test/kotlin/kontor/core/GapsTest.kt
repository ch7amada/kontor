package kontor.core

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Balance and Gap check. The `saldo-N` fixtures form a consistent Giro sequence:
 * 500,00 (after -20,00) -> 490,00 (-10,00) -> 485,00 (-5,00) -> 585,00 (+100,00).
 */
class GapsTest {
    private val label = "Sparkasse"
    private val day1 = Instant.parse("2026-03-10T09:00:00Z")
    private val day2 = Instant.parse("2026-03-11T09:00:00Z")
    private val day3 = Instant.parse("2026-03-12T09:00:00Z")
    private val day4 = Instant.parse("2026-03-13T09:00:00Z")

    private fun TestKontor.giro() = service.accounts().single { it.name == "Giro" }

    private suspend fun TestKontor.pullFrom(vararg mails: Pair<String, Instant>) {
        service.createImportRule(ImportRuleRequest(SelectorType.LABEL, label, giro().id, LocalDate(2026, 3, 1)))
        mails.forEach { (fixture, at) -> mailbox.add(fixture, at, labels = setOf(label)) }
        val result = service.pull()
        assertEquals(mails.size, result.newEmails)
        assertEquals(0, result.unreadable)
    }

    private suspend fun TestKontor.pull(vararg mails: Pair<String, Instant>) {
        mails.forEach { (fixture, at) -> mailbox.add(fixture, at, labels = setOf(label)) }
        service.pull()
    }

    private fun TestKontor.createManual(
        accountId: Long,
        cents: Long,
        direction: Direction = Direction.OUT,
        date: LocalDate = LocalDate(2026, 3, 11),
    ) = service.createTransaction(CreateTransactionRequest(accountId, date, cents, direction, "Nachtrag"))

    @Test
    fun theLatestGiroBalanceIsRecordedAndANeatSequenceCreatesNoGap() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-2" to day2, "saldo-3" to day3)

        val overview = service.overview()
        val giro = overview.balances.single { it.name == "Giro" }
        assertEquals(48_500L, giro.balanceCents)
        assertEquals(LocalDate(2026, 3, 12), giro.asOf)
        assertEquals(null, overview.balances.single { it.name == "Bargeld" }.balanceCents)
        assertEquals(emptyList(), overview.openGaps)
        assertEquals(emptyList(), service.gaps())
    }

    @Test
    fun theFirstEmailOfAnAccountOnlySetsTheStartingBalance() = kontorTest {
        pullFrom("saldo-1" to day1)

        assertEquals(50_000L, service.overview().balances.single { it.name == "Giro" }.balanceCents)
        assertEquals(emptyList(), service.gaps())
    }

    @Test
    fun aMissingEmailRecordsAGapWithTheMissingAmountAndDateRange() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)

        val gap = service.gaps().single()
        assertEquals(-1_000L, gap.missingCents)
        assertEquals(LocalDate(2026, 3, 10), gap.fromDate)
        assertEquals(LocalDate(2026, 3, 12), gap.toDate)
        assertEquals(GapState.OPEN, gap.state)
        assertEquals(giro().id, gap.accountId)
        assertEquals(listOf(gap), service.overview().openGaps)
        assertEquals(48_500L, service.overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun anUnseenIncomingTransactionGivesAPositiveMissingAmount() = kontorTest {
        pullFrom("saldo-1" to day1, "income" to day2)

        assertEquals(11_240L, service.gaps().single().missingCents)
    }

    @Test
    fun aGapIsNotRecordedTwiceByLaterPulls() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        pull()
        pull("saldo-4" to day4)

        assertEquals(1, service.gaps().size)
    }

    @Test
    fun aManualGiroTransactionForTheMissingAmountFillsTheGap() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        createManual(giro().id, 1_000, Direction.OUT)

        val gap = service.gaps().single()
        assertEquals(GapState.FILLED, gap.state)
        assertNotNull(gap.resolvedAt)
        assertEquals(emptyList(), service.overview().openGaps)
    }

    @Test
    fun aManualTransactionOfAnotherAmountOrOnAnotherAccountLeavesTheGapOpen() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        val bargeld = service.accounts().single { it.name == "Bargeld" }

        createManual(giro().id, 999, Direction.OUT)
        createManual(giro().id, 1_000, Direction.IN)
        createManual(bargeld.id, 1_000, Direction.OUT)

        assertEquals(GapState.OPEN, service.gaps().single().state)
    }

    @Test
    fun anIncomingGapIsFilledByAnIncomingTransaction() = kontorTest {
        pullFrom("saldo-1" to day1, "income" to day2)
        createManual(giro().id, 11_240, Direction.IN)

        assertEquals(GapState.FILLED, service.gaps().single().state)
    }

    @Test
    fun acknowledgingRemovesTheWarningButKeepsARecord() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        val open = service.gaps().single()

        val ack = service.acknowledgeGap(open.id)

        assertEquals(GapState.ACKNOWLEDGED, ack.state)
        assertEquals(emptyList(), service.overview().openGaps)
        val kept = service.gaps().single()
        assertEquals(open.id, kept.id)
        assertEquals(GapState.ACKNOWLEDGED, kept.state)
        assertEquals(open.missingCents, kept.missingCents)
        assertNotNull(kept.resolvedAt)
        assertEquals(listOf(kept), service.gaps(GapState.ACKNOWLEDGED))
        assertEquals(emptyList(), service.gaps(GapState.OPEN))
    }

    @Test
    fun anAcknowledgedGapIsNotFilledByALaterMatchingTransaction() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        service.acknowledgeGap(service.gaps().single().id)

        createManual(giro().id, 1_000, Direction.OUT)

        assertEquals(GapState.ACKNOWLEDGED, service.gaps().single().state)
    }

    @Test
    fun acknowledgingAFilledOrUnknownGapIsRefused() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        createManual(giro().id, 1_000, Direction.OUT)

        assertKontorError(KontorErrorKind.CONFLICT) { service.acknowledgeGap(service.gaps().single().id) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.acknowledgeGap(999) }
        assertEquals(GapState.FILLED, service.gaps().single().state)
    }

    @Test
    fun emailsDeliveredOutOfOrderAreCheckedInReceivedOrder() = kontorTest {
        pullFrom("saldo-3" to day3, "saldo-1" to day1, "saldo-2" to day2)

        assertEquals(emptyList(), service.gaps())
        assertEquals(48_500L, service.overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun aLateEmailThatClosesAnOpenGapRemovesIt() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        assertEquals(-1_000L, service.gaps().single().missingCents)

        pull("saldo-2" to day2)

        assertEquals(emptyList(), service.gaps())
        assertEquals(emptyList(), service.overview().openGaps)
        assertEquals(48_500L, service.overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun aLateEmailCanLeaveARemainingGapWithANarrowerRange() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-4" to day4)
        assertEquals(-1_500L, service.gaps().single().missingCents)

        pull("saldo-3" to day3)

        val gap = service.gaps().single()
        assertEquals(-1_000L, gap.missingCents)
        assertEquals(LocalDate(2026, 3, 10), gap.fromDate)
        assertEquals(LocalDate(2026, 3, 12), gap.toDate)
    }

    @Test
    fun aDeletedImportedTransactionDoesNotRaiseAGapWhenItsEmailIsCheckedAgain() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day3)
        val imported = service.transactions().single { it.amountCents == -500L }
        service.deleteTransaction(imported.id)

        pull("saldo-2" to day2)

        assertEquals(emptyList(), service.gaps())
    }

    @Test
    fun aLateEmailDoesNotReopenAnAcknowledgedGap() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-4" to day4)
        val acknowledged = service.acknowledgeGap(service.gaps().single().id)

        pull("saldo-3" to day3)

        assertTrue(service.gaps().any { it.id == acknowledged.id && it.state == GapState.ACKNOWLEDGED })
        assertEquals(emptyList(), service.overview().openGaps.filter { it.id == acknowledged.id })
    }

    @Test
    fun emailsReceivedInWrongOrderChainByBalanceAndKeepTheLatestKontostand() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day2, "saldo-2" to day3)

        assertEquals(emptyList(), service.gaps())
        assertEquals(emptyList(), service.overview().openGaps)
        val giro = service.overview().balances.single { it.name == "Giro" }
        assertEquals(48_500L, giro.balanceCents)
        assertEquals(LocalDate(2026, 3, 11), giro.asOf)
    }

    @Test
    fun aLateEmailArrivingWithANewerTimestampClearsTheOpenGapAndKeepsTheRealBalance() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-3" to day2)
        assertEquals(-1_000L, service.gaps().single().missingCents)

        pull("saldo-2" to day4)

        assertEquals(emptyList(), service.gaps())
        assertEquals(emptyList(), service.overview().openGaps)
        assertEquals(48_500L, service.overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun aShuffledBatchWithIdenticalOrScrambledTimestampsChainsCleanly() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-4" to day2, "saldo-2" to day2, "saldo-3" to day3)

        assertEquals(emptyList(), service.gaps())
        assertEquals(58_500L, service.overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun outOfOrderEmailsAfterAGenuineGapLeaveOnlyTheRealGap() = kontorTest {
        pullFrom("saldo-1" to day1, "saldo-4" to day2, "saldo-3" to day3)

        val gap = service.gaps().single()
        assertEquals(-1_000L, gap.missingCents)
        assertEquals(GapState.OPEN, gap.state)
        assertEquals(58_500L, service.overview().balances.single { it.name == "Giro" }.balanceCents)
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

        val cyclic = orderBalanceSteps(
            listOf(
                step(1, "2026-03-10T09:00:00Z", balance = 50_000, booked = -2_000),
                step(3, "2026-03-11T09:00:00Z", balance = 50_000, booked = 1_000),
                step(4, "2026-03-12T09:00:00Z", balance = 48_000, booked = -2_000),
                step(2, "2026-03-13T09:00:00Z", balance = 49_000, booked = -1_000),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L, 4L), cyclic.map { it.emailId })

        val withSelfLoop = orderBalanceSteps(
            listOf(
                step(1, "2026-03-10T09:00:00Z", balance = 50_000, booked = -2_000),
                step(2, "2026-03-11T09:00:00Z", balance = 49_000, booked = -1_000),
                step(3, "2026-03-12T09:00:00Z", balance = 50_000, booked = 0),
            ),
        )
        assertEquals(listOf(1L, 3L, 2L), withSelfLoop.map { it.emailId })

        val coincidental = orderBalanceSteps(
            listOf(
                step(1, "2026-03-01T09:00:00Z", balance = 0, booked = -5_000),
                step(2, "2026-03-03T09:00:00Z", balance = 15_000, booked = -5_000),
                step(3, "2026-03-20T09:00:00Z", balance = 10_000, booked = 10_000),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L), coincidental.map { it.emailId })

        val quietThenSwapped = orderBalanceSteps(
            listOf(
                step(1, "2026-03-01T09:00:00Z", balance = 50_000, booked = -2_000),
                step(3, "2026-03-16T09:00:00Z", balance = 48_500, booked = -500),
                step(2, "2026-03-16T09:05:00Z", balance = 49_000, booked = -1_000),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L), quietThenSwapped.map { it.emailId })
    }

    private fun TestKontor.resolveReview(cents: Long, direction: Direction = Direction.OUT, accountId: Long? = null) {
        val email = service.reviewEmails().single()
        service.resolveEmail(
            email.id,
            ResolveEmailRequest(accountId ?: giro().id, listOf(ResolveTransactionRequest(LocalDate(2026, 3, 11), cents, direction, "Bäckerei Muster"))),
        )
    }

    @Test
    fun transactionsEnteredForAnUnreadableEmailCountTowardsTheNextBalance() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2)
        resolveReview(1_000)

        pull("saldo-3" to day3)

        assertEquals(emptyList(), service.gaps())
    }

    @Test
    fun resolvingAnUnreadableEmailRechecksTheNextBalanceAndDropsTheGapItExplains() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)
        assertEquals(-1_000L, service.gaps().single().missingCents)

        resolveReview(1_000)

        assertEquals(emptyList(), service.gaps())
        assertEquals(emptyList(), service.overview().openGaps)
    }

    @Test
    fun resolvingPartOfTheMissingAmountLeavesTheRestAsTheGap() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)

        resolveReview(400)

        val gap = service.gaps().single()
        assertEquals(-600L, gap.missingCents)
        assertEquals(GapState.OPEN, gap.state)
    }

    @Test
    fun resolvingOntoAnotherAccountDoesNotExplainAGiroGap() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)

        resolveReview(1_000, accountId = service.accounts().single { it.name == "Bargeld" }.id)

        assertEquals(-1_000L, service.gaps().single { it.state == GapState.OPEN }.missingCents)
    }

    @Test
    fun resolvingDoesNotTouchAnAcknowledgedGap() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)
        val acknowledged = service.acknowledgeGap(service.gaps().single().id)

        resolveReview(1_000)

        assertEquals(listOf(acknowledged), service.gaps())
    }

    @Test
    fun transactionsEnteredForAnEmailAfterTheLatestBalanceCountTowardsTheKontostand() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2)
        resolveReview(1_000)

        val giro = service.overview().balances.single { it.name == "Giro" }
        assertEquals(49_000L, giro.balanceCents)
        assertEquals(LocalDate(2026, 3, 11), giro.asOf)

        pull("saldo-3" to day3)
        assertEquals(48_500L, service.overview().balances.single { it.name == "Giro" }.balanceCents)
    }

    @Test
    fun transactionsEnteredForAnEmailBeforeTheLatestBalanceDoNotChangeTheKontostand() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2, "saldo-3" to day3)
        resolveReview(1_000)

        val giro = service.overview().balances.single { it.name == "Giro" }
        assertEquals(48_500L, giro.balanceCents)
        assertEquals(LocalDate(2026, 3, 12), giro.asOf)
    }

    @Test
    fun transactionsEnteredOntoAnAccountWithoutABalanceDoNotGiveItOne() = kontorTest {
        pullFrom("saldo-1" to day1)
        pull("unreadable-line" to day2)
        resolveReview(1_000, accountId = service.accounts().single { it.name == "Bargeld" }.id)

        assertEquals(null, service.overview().balances.single { it.name == "Bargeld" }.balanceCents)
        assertEquals(50_000L, service.overview().balances.single { it.name == "Giro" }.balanceCents)
    }
}
