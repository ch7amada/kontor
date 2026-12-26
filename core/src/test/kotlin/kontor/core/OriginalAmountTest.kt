package kontor.core

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class OriginalAmountTest {
    private val label = "Sparkasse"
    private val dollars = OriginalAmount(1_500, "USD")

    @Test
    fun formatsInTheCurrencysMinorUnits() {
        assertEquals("15,00 USD", formatOriginalAmount(OriginalAmount(1_500, "USD")))
        assertEquals("1.500 JPY", formatOriginalAmount(OriginalAmount(1_500, "JPY")))
        assertEquals("1,250 KWD", formatOriginalAmount(OriginalAmount(1_250, "KWD")))
        assertEquals("0,05 GBP", formatOriginalAmount(OriginalAmount(5, "GBP")))
    }

    @Test
    fun parsesGermanAmountsIntoMinorUnits() {
        assertEquals(1_250L, parseMinorUnits("12,5", "USD"))
        assertEquals(150_000L, parseMinorUnits("1.500,00", "CHF"))
        assertEquals(1_500L, parseMinorUnits("1.500", "JPY"))
        assertNull(parseMinorUnits("15,5", "JPY"))
        assertEquals(1_250L, parseMinorUnits("1,25", "KWD"))
        assertNull(parseMinorUnits("1,2345", "KWD"))
        assertNull(parseMinorUnits("abc", "USD"))
        assertNull(parseMinorUnits("", "JPY"))
    }

    @Test
    fun aValidOriginalAmountHasAForeignIsoCodeAndAPositiveAmount() {
        assertNull(originalAmountProblem(OriginalAmount(1, "USD")))
        assertNotNull(originalAmountProblem(OriginalAmount(1, "usd")))
        assertNotNull(originalAmountProblem(OriginalAmount(1, "US")))
        assertNotNull(originalAmountProblem(OriginalAmount(1, "EUR")))
        assertNotNull(originalAmountProblem(OriginalAmount(0, "USD")))
    }

    private fun TestKontor.account(name: String) = service.accounts().single { it.name == name }

    private fun TestKontor.create(original: OriginalAmount?, cents: Long = 1_380) =
        service.createTransaction(
            CreateTransactionRequest(account("Bargeld").id, LocalDate(2026, 3, 12), cents, Direction.OUT, "Diner New York", originalAmount = original),
        )

    @Test
    fun aManualTransactionKeepsItsOriginalAmount() = kontorTest {
        val created = create(dollars)

        assertEquals(dollars, created.originalAmount)
        assertEquals(dollars, service.transactions().single().originalAmount)
        assertEquals(-1_380L, service.transactions().single().amountCents)
    }

    @Test
    fun theOriginalAmountIsOptional() = kontorTest {
        create(null)
        assertNull(service.transactions().single().originalAmount)
    }

    @Test
    fun totalsCountOnlyTheEuroAmount() = kontorTest(TestClock(Instant.parse("2026-03-14T09:30:00Z"))) {
        create(OriginalAmount(1_000_000, "JPY"), cents = 6_000)

        val overview = service.overview()
        val spending = overview.spending!!
        assertEquals(-6_000L, spending.netCents)
        assertEquals(6_000L, spending.expenseCents)
    }

    @Test
    fun anInvalidOriginalAmountIsRejected() = kontorTest {
        for (invalid in listOf(OriginalAmount(1_500, "usd"), OriginalAmount(1_500, "US"), OriginalAmount(1_500, "USDX"), OriginalAmount(1_500, "EUR"), OriginalAmount(0, "USD"))) {
            assertKontorError(KontorErrorKind.BAD_REQUEST) { create(invalid) }
        }
        assertEquals(emptyList(), service.transactions())
    }

    @Test
    fun theOriginalAmountOfAManualTransactionCanBeSetChangedAndCleared() = kontorTest {
        val created = create(null)

        assertEquals(dollars, service.updateTransaction(created.id, UpdateTransactionRequest(originalAmount = dollars)).originalAmount)
        assertEquals(dollars, service.updateTransaction(created.id, UpdateTransactionRequest(note = "Frühstück")).originalAmount)
        val pounds = OriginalAmount(1_200, "GBP")
        assertEquals(pounds, service.updateTransaction(created.id, UpdateTransactionRequest(originalAmount = pounds)).originalAmount)
        assertNull(service.updateTransaction(created.id, UpdateTransactionRequest(clearOriginalAmount = true)).originalAmount)

        assertKontorError(KontorErrorKind.BAD_REQUEST) {
            service.updateTransaction(created.id, UpdateTransactionRequest(originalAmount = OriginalAmount(1, "EUR")))
        }
        assertKontorError(KontorErrorKind.BAD_REQUEST) {
            service.updateTransaction(created.id, UpdateTransactionRequest(originalAmount = dollars, clearOriginalAmount = true))
        }
        assertNull(service.transactions().single().originalAmount)
    }

    @Test
    fun anImportedTransactionsOriginalAmountIsLocked() = kontorTest {
        service.createImportRule(ImportRuleRequest(SelectorType.LABEL, label, account("Giro").id, LocalDate(2026, 3, 1)))
        mailbox.add("netto-single", Instant.parse("2026-03-13T09:15:00Z"), labels = setOf(label))
        service.pull()
        val imported = service.transactions().single()

        assertKontorError(KontorErrorKind.LOCKED, IMPORTED_FIELD_LOCKED) {
            service.updateTransaction(imported.id, UpdateTransactionRequest(originalAmount = dollars))
        }
        assertEquals(listOf(imported), service.transactions())
    }

    @Test
    fun aTransactionEnteredInPruefenKeepsItsOriginalAmount() = kontorTest {
        service.createImportRule(ImportRuleRequest(SelectorType.LABEL, label, account("Giro").id, LocalDate(2026, 3, 1)))
        mailbox.add("unreadable-line", Instant.parse("2026-03-13T09:15:00Z"), labels = setOf(label))
        service.pull()
        val email = service.reviewEmails().single()
        val line = ResolveTransactionRequest(LocalDate(2026, 3, 13), 4_500, Direction.OUT, "Tankstelle Muster", originalAmount = OriginalAmount(52_00, "CHF"))

        service.resolveEmail(email.id, ResolveEmailRequest(account("Giro").id, listOf(line)))

        assertEquals(OriginalAmount(52_00, "CHF"), service.transactions().single().originalAmount)
        val invalid = line.copy(originalAmount = OriginalAmount(1, "chf"))
        mailbox.add("unreadable-line", Instant.parse("2026-03-13T10:15:00Z"), labels = setOf(label), messageId = "<second@test>")
        service.pull()
        val second = service.reviewEmails().single()
        assertKontorError(KontorErrorKind.BAD_REQUEST) {
            service.resolveEmail(second.id, ResolveEmailRequest(account("Giro").id, listOf(invalid)))
        }
    }
}
