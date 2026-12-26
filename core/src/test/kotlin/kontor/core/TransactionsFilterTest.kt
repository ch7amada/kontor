package kontor.core

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class TransactionsFilterTest {
    private val label = "Sparkasse"

    private fun TestKontor.account(name: String) = service.accounts().single { it.name == name }
    private fun TestKontor.category(name: String) = service.categories().single { it.name == name }

    private fun TestKontor.manual(account: String, date: LocalDate, merchant: String, note: String? = null): Transaction =
        service.createTransaction(CreateTransactionRequest(account(account).id, date, 500, Direction.OUT, merchant, note))

    private fun TestKontor.categorize(tx: Transaction, category: Category) {
        service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = category.id))
    }

    private suspend fun TestKontor.importedMarch() {
        service.createImportRule(ImportRuleRequest(SelectorType.LABEL, label, account("Giro").id, LocalDate(2026, 3, 1)))
        mailbox.add("saldo-1", Instant.parse("2026-03-10T09:00:00Z"), labels = setOf(label))
        mailbox.add("saldo-2", Instant.parse("2026-03-11T09:00:00Z"), labels = setOf(label))
        mailbox.add("saldo-3", Instant.parse("2026-03-12T09:00:00Z"), labels = setOf(label))
        service.pull()
    }

    private fun List<Transaction>.merchants() = map { it.merchant }

    @Test
    fun withoutFiltersEverythingIsListed() = kontorTest {
        importedMarch()
        manual("Bargeld", LocalDate(2026, 2, 20), "Bäckerei Schmidt")
        assertEquals(4, service.transactions().size)
    }

    @Test
    fun searchMatchesTheMerchantCaseInsensitivelyAsASubstring() = kontorTest {
        importedMarch()
        assertEquals(listOf("Café Beispiel", "Markt Beispiel"), service.transactions(query = "BEISPIEL").merchants().sorted())
        assertEquals(listOf("Bäckerei Muster"), service.transactions(query = "ckerei mus").merchants())
    }

    @Test
    fun searchIsCaseInsensitiveForUmlautsToo() = kontorTest {
        importedMarch()
        assertEquals(listOf("Bäckerei Muster"), service.transactions(query = "BÄCKEREI").merchants())
        assertEquals(listOf("Café Beispiel"), service.transactions(query = "café").merchants())
    }

    @Test
    fun searchAlsoMatchesTheNote() = kontorTest {
        importedMarch()
        manual("Bargeld", LocalDate(2026, 3, 13), "Kiosk", note = "Geschenk für Oma")
        assertEquals(listOf("Kiosk"), service.transactions(query = "oma").merchants())
        assertEquals(listOf("Kiosk"), service.transactions(query = "geschenk FÜR").merchants())
    }

    @Test
    fun searchTreatsPercentAndUnderscoreLiterally() = kontorTest {
        manual("Bargeld", LocalDate(2026, 3, 13), "Kiosk", note = "100% Rabatt")
        manual("Bargeld", LocalDate(2026, 3, 13), "Laden")
        assertEquals(listOf("Kiosk"), service.transactions(query = "100%").merchants())
        assertEquals(emptyList(), service.transactions(query = "_"))
    }

    @Test
    fun aBlankSearchDoesNotFilter() = kontorTest {
        importedMarch()
        assertEquals(3, service.transactions(query = "   ").size)
    }

    @Test
    fun monthFiltersByTheTransactionDate() = kontorTest {
        importedMarch()
        manual("Bargeld", LocalDate(2026, 2, 28), "Februar")
        manual("Bargeld", LocalDate(2026, 4, 1), "April")
        assertEquals(listOf("Februar"), service.transactions(month = "2026-02").merchants())
        assertEquals(listOf("April"), service.transactions(month = "2026-04").merchants())
        assertEquals(3, service.transactions(month = "2026-03").size)
        assertEquals(emptyList(), service.transactions(month = "2025-03"))
    }

    @Test
    fun accountFiltersByAccount() = kontorTest {
        importedMarch()
        manual("Bargeld", LocalDate(2026, 3, 13), "Kiosk")
        assertEquals(listOf("Kiosk"), service.transactions(accountId = account("Bargeld").id).merchants())
        assertEquals(3, service.transactions(accountId = account("Giro").id).size)
    }

    @Test
    fun categoryFiltersByCategory() = kontorTest {
        importedMarch()
        val food = category("Lebensmittel")
        val markt = service.transactions(query = "Markt").single()
        categorize(markt, food)
        categorize(service.transactions(query = "Café").single(), category("Restaurant"))
        assertEquals(listOf(markt.id), service.transactions(categoryId = food.id).map { it.id })
    }

    @Test
    fun filtersCombineWithAnd() = kontorTest {
        importedMarch()
        val kiosk = manual("Bargeld", LocalDate(2026, 3, 13), "Kiosk Beispiel")
        manual("Bargeld", LocalDate(2026, 2, 13), "Kiosk Beispiel")
        val food = category("Lebensmittel")
        categorize(kiosk, food)
        categorize(service.transactions(query = "Markt").single(), food)

        val bargeld = account("Bargeld").id
        assertEquals(listOf(kiosk.id), service.transactions(month = "2026-03", categoryId = food.id, accountId = bargeld, query = "beispiel").map { it.id })
        assertEquals(emptyList(), service.transactions(month = "2026-03", categoryId = food.id, accountId = bargeld, query = "markt"))
        assertEquals(listOf("Kiosk Beispiel", "Markt Beispiel"), service.transactions(month = "2026-03", categoryId = food.id).merchants().sorted())
    }

    @Test
    fun filteredListKeepsNewestFirst() = kontorTest {
        importedMarch()
        assertEquals(listOf(12, 11, 10), service.transactions(month = "2026-03").map { it.date.day })
    }

    @Test
    fun aMalformedMonthIsRejected() = kontorTest {
        for (month in listOf("2026-3", "2026-13", "März", "2026-03-01")) {
            assertKontorError(KontorErrorKind.BAD_REQUEST) { service.transactions(month = month) }
        }
    }
}
