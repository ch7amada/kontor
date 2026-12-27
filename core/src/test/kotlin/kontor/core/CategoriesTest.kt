package kontor.core

import kotlinx.datetime.LocalDate
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/** Categories, the Category and note of a Transaction, and the Merchant Category. */
class CategoriesTest {
    private val arrived = Instant.parse("2026-03-13T09:15:00Z")
    private val label = "Sparkasse"

    private fun TestKontor.category(name: String) = service.categories().single { it.name == name }

    private fun TestKontor.manual(merchant: String): Transaction =
        service.createTransaction(
            CreateTransactionRequest(
                service.accounts().single { it.name == "Bargeld" }.id,
                LocalDate(2026, 3, 12),
                500,
                Direction.OUT,
                merchant,
            ),
        )

    private fun TestKontor.rule() {
        service.createImportRule(
            ImportRuleRequest(SelectorType.LABEL, label, service.accounts().single { it.name == "Giro" }.id, LocalDate(2026, 3, 1)),
        )
    }

    private suspend fun TestKontor.pullEmail(fixture: String, n: Int = 1) {
        mailbox.add(fixture, arrived, labels = setOf(label), messageId = "<$fixture-$n@test>")
        service.pull()
    }

    @Test
    fun defaultCategoriesExistOnFirstStart() = kontorTest {
        assertEquals(
            listOf("Lebensmittel", "Restaurant", "Transport", "Shopping", "Abos", "Wohnen", "Gesundheit", "Einkommen", "Sonstiges"),
            service.categories().map { it.name },
        )
    }

    @Test
    fun deletedDefaultsAreNotSeededAgainOnRestart() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runKontor(file) {
                service.categories().forEach { service.deleteCategory(it.id) }
                service.createCategory("Eigene")
            }
            runKontor(file) { assertEquals(listOf("Eigene"), service.categories().map { it.name }) }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun categoriesCanBeAddedAndRenamed() = kontorTest {
        val created = service.createCategory("  Haustier ")
        assertEquals("Haustier", created.name)

        val renamed = service.renameCategory(created.id, "Tiere")
        assertEquals(Category(created.id, "Tiere"), renamed)
        assertEquals("Tiere", service.categories().last().name)
        assertEquals(10, service.categories().size)
    }

    @Test
    fun invalidCategoryNamesAreRejected() = kontorTest {
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.createCategory("   ") }
        assertKontorError(KontorErrorKind.CONFLICT) { service.createCategory("lebensmittel") }
        assertKontorError(KontorErrorKind.CONFLICT) { service.renameCategory(category("Abos").id, "Wohnen") }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.renameCategory(9999, "X") }
        assertEquals(9, service.categories().size)
    }

    @Test
    fun aCategoryMayBeRenamedToItsOwnNameInOtherCase() = kontorTest {
        service.renameCategory(category("Abos").id, "ABOS")
        assertEquals(true, service.categories().any { it.name == "ABOS" })
    }

    @Test
    fun deletingACategoryLeavesItsTransactionsUncategorized() = kontorTest {
        val food = category("Lebensmittel")
        val tx = manual("Bäckerei")
        service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = food.id))

        service.deleteCategory(food.id)

        assertEquals(false, service.categories().any { it.id == food.id })
        val after = service.transactions().single()
        assertEquals(tx.id, after.id)
        assertNull(after.categoryId)
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.deleteCategory(food.id) }
    }

    @Test
    fun deletingACategoryRemovesItsMerchantCategoryEntries() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val food = category("Lebensmittel")
        service.updateTransaction(service.transactions().single().id, UpdateTransactionRequest(categoryId = food.id))
        service.deleteCategory(food.id)

        pullEmail("netto-single", 2)

        assertEquals(setOf(null), service.transactions().map { it.categoryId }.toSet())
    }

    @Test
    fun aTransactionsCategoryAndNoteCanBeSetAndCleared() = kontorTest {
        val tx = manual("Bäckerei")
        val food = category("Lebensmittel")

        val updated = service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = food.id, note = "Brötchen"))
        assertEquals(food.id, updated.categoryId)
        assertEquals("Brötchen", updated.note)
        assertEquals(updated, service.transactions().single())

        val cleared = service.updateTransaction(tx.id, UpdateTransactionRequest(note = "  ", clearCategory = true))
        assertNull(cleared.categoryId)
        assertNull(cleared.note)
    }

    @Test
    fun theNoteAndCategoryOfAnImportedTransactionAreEditable() = kontorTest {
        rule()
        pullEmail("netto-single")
        val imported = service.transactions().single()
        val food = category("Lebensmittel")

        service.updateTransaction(imported.id, UpdateTransactionRequest(categoryId = food.id, note = "Wocheneinkauf"))

        assertEquals(imported.copy(categoryId = food.id, note = "Wocheneinkauf"), service.transactions().single())
    }

    @Test
    fun unknownTransactionOrCategoryIsNotFound() = kontorTest {
        val tx = manual("Bäckerei")
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.updateTransaction(9999, UpdateTransactionRequest(categoryId = category("Abos").id)) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = 9999)) }
        assertNull(service.transactions().single().categoryId)
    }

    @Test
    fun settingACategoryMakesItTheMerchantCategoryForNewImports() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val first = service.transactions().single()
        assertNull(first.categoryId)
        val food = category("Lebensmittel")
        service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = food.id))

        pullEmail("netto-single", 2)

        assertEquals(listOf(food.id, food.id), service.transactions().sortedBy { it.id }.map { it.categoryId })
    }

    @Test
    fun settingACategoryAlsoCategorizesExistingUncategorizedTransactionsOfTheSameMerchant() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        pullEmail("netto-single", 2)
        val manualSame = manual("Markt Beispiel")
        val otherMerchant = manual("Bäckerei Muster")
        val variantMerchant = manual("Markt Beispiel.")
        val food = category("Lebensmittel")

        val firstImported = service.transactions().filter { it.origin == Origin.EMAIL }.minBy { it.id }
        service.updateTransaction(firstImported.id, UpdateTransactionRequest(categoryId = food.id))

        val byId = service.transactions().associateBy { it.id }
        assertEquals(
            listOf(food.id, food.id),
            service.transactions().filter { it.origin == Origin.EMAIL }.map { it.categoryId },
        )
        assertEquals(food.id, byId.getValue(manualSame.id).categoryId)
        assertNull(byId.getValue(otherMerchant.id).categoryId)
        assertNull(byId.getValue(variantMerchant.id).categoryId)
    }

    @Test
    fun settingACategoryDoesNotOverwriteAlreadyCategorizedTransactionsOfTheSameMerchant() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        pullEmail("netto-single", 2)
        pullEmail("netto-single", 3)
        val (first, second, third) = service.transactions().sortedBy { it.id }
        val food = category("Lebensmittel")
        val shopping = category("Shopping")

        service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = food.id))
        service.updateTransaction(third.id, UpdateTransactionRequest(clearCategory = true))
        service.updateTransaction(second.id, UpdateTransactionRequest(categoryId = shopping.id))

        val byId = service.transactions().associateBy { it.id }
        assertEquals(food.id, byId.getValue(first.id).categoryId)
        assertEquals(shopping.id, byId.getValue(second.id).categoryId)
        assertEquals(shopping.id, byId.getValue(third.id).categoryId)
    }

    @Test
    fun newManualAndReviewTransactionsAlsoGetTheSavedMerchantCategory() = kontorTest {
        rule()
        val food = category("Lebensmittel")
        val first = manual("Markt Beispiel")
        service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = food.id))

        val secondManual = manual("Markt Beispiel")
        assertEquals(food.id, secondManual.categoryId)

        mailbox.add("unreadable-line", arrived, labels = setOf(label))
        service.pull()
        val email = service.reviewEmails().single()
        val resolved = service.resolveEmail(
            email.id,
            ResolveEmailRequest(
                email.accountId,
                listOf(
                    ResolveTransactionRequest(LocalDate(2026, 3, 13), 890, Direction.OUT, "Markt Beispiel"),
                    ResolveTransactionRequest(LocalDate(2026, 3, 13), 4500, Direction.OUT, "Tankstelle Muster"),
                ),
            ),
        )
        assertEquals(listOf(food.id, null), resolved.map { it.categoryId })
    }

    @Test
    fun changingAMerchantCategoryAlsoCategorizesExistingUncategorizedTransactions() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        pullEmail("netto-single", 2)
        val (first, second) = service.transactions().sortedBy { it.id }
        val food = category("Lebensmittel")
        val shopping = category("Shopping")
        service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = food.id))
        service.updateTransaction(second.id, UpdateTransactionRequest(clearCategory = true))

        service.changeMerchantCategory("Markt Beispiel", shopping.id)

        val byId = service.transactions().associateBy { it.id }
        assertEquals(food.id, byId.getValue(first.id).categoryId)
        assertEquals(shopping.id, byId.getValue(second.id).categoryId)
    }

    @Test
    fun applyMerchantCategoriesCategorizesUncategorizedTransactionsAndPreservesExistingCategories() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        pullEmail("netto-single", 2)
        pullEmail("netto-single", 3)
        val other = manual("Bäckerei Muster")
        val (first, second, third) = service.transactions().filter { it.origin == Origin.EMAIL }.sortedBy { it.id }
        val food = category("Lebensmittel")
        val shopping = category("Shopping")

        service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = food.id))
        service.updateTransaction(second.id, UpdateTransactionRequest(categoryId = shopping.id))
        service.updateTransaction(third.id, UpdateTransactionRequest(clearCategory = true))

        val updated = service.applyMerchantCategories()

        assertEquals(1, updated)
        val byId = service.transactions().associateBy { it.id }
        assertEquals(food.id, byId.getValue(first.id).categoryId)
        assertEquals(shopping.id, byId.getValue(second.id).categoryId)
        assertEquals(shopping.id, byId.getValue(third.id).categoryId)
        assertNull(byId.getValue(other.id).categoryId)
        assertEquals(0, service.applyMerchantCategories())
    }

    @Test
    fun resavingAnAlreadyCategorizedTransactionMatchingItsMerchantCategoryFillsInUncategorizedSiblings() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        pullEmail("netto-single", 2)
        val (first, second) = service.transactions().sortedBy { it.id }
        val food = category("Lebensmittel")

        service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = food.id))
        service.updateTransaction(second.id, UpdateTransactionRequest(clearCategory = true))
        assertNull(service.transactions().single { it.id == second.id }.categoryId)

        service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = food.id))

        assertEquals(food.id, service.transactions().single { it.id == second.id }.categoryId)
    }

    @Test
    fun aManualTransactionSetsTheMerchantCategoryToo() = kontorTest {
        rule()
        val food = category("Lebensmittel")
        service.updateTransaction(manual("Markt Beispiel").id, UpdateTransactionRequest(categoryId = food.id))

        pullEmail("netto-single")

        assertEquals(food.id, service.transactions().single { it.origin == Origin.EMAIL }.categoryId)
    }

    @Test
    fun theLastCategoryChosenForAMerchantWins() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val id = service.transactions().single().id
        service.updateTransaction(id, UpdateTransactionRequest(categoryId = category("Lebensmittel").id))
        service.updateTransaction(id, UpdateTransactionRequest(categoryId = category("Shopping").id))

        pullEmail("netto-single", 2)

        assertEquals(category("Shopping").id, service.transactions().maxBy { it.id }.categoryId)
    }

    @Test
    fun aCategoryExceptionLeavesTheMerchantCategoryAndOtherTransactionsAlone() = kontorTest {
        val food = category("Lebensmittel")
        val shopping = category("Shopping")
        val first = manual("Markt Beispiel")
        val second = manual("Markt Beispiel")

        val exception = service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = shopping.id, categoryException = true))
        assertEquals(shopping.id, exception.categoryId)
        assertEquals(true, exception.categoryException)
        assertEquals(emptyList(), service.merchantCategories())
        assertNull(service.transactions().single { it.id == second.id }.categoryId)

        service.updateTransaction(second.id, UpdateTransactionRequest(categoryId = food.id))
        // Later edits that leave the flag alone keep it an exception.
        service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = category("Abos").id))
        assertEquals(listOf(MerchantCategory("Markt Beispiel", food.id)), service.merchantCategories())
        assertEquals(food.id, manual("Markt Beispiel").categoryId)
    }

    @Test
    fun anUncategorizedExceptionIsNeverFilledInAutomatically() = kontorTest {
        val food = category("Lebensmittel")
        val exception = manual("Markt Beispiel")
        val other = manual("Markt Beispiel")
        service.updateTransaction(exception.id, UpdateTransactionRequest(clearCategory = true, categoryException = true))

        service.updateTransaction(other.id, UpdateTransactionRequest(categoryId = food.id))
        service.changeMerchantCategory("Markt Beispiel", category("Shopping").id)

        assertEquals(0, service.applyMerchantCategories())
        assertNull(service.transactions().single { it.id == exception.id }.categoryId)
    }

    @Test
    fun endingAnExceptionTeachesItsCategory() = kontorTest {
        val shopping = category("Shopping")
        val tx = manual("Markt Beispiel")
        val other = manual("Markt Beispiel")
        service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = shopping.id, categoryException = true))

        service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = shopping.id, categoryException = false))

        assertEquals(listOf(MerchantCategory("Markt Beispiel", shopping.id)), service.merchantCategories())
        assertEquals(shopping.id, service.transactions().single { it.id == other.id }.categoryId)
    }

    @Test
    fun savingOnlyANoteDoesNotChangeTheMerchantCategory() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        pullEmail("netto-single", 2)
        val (a, b) = service.transactions().sortedBy { it.id }
        val food = category("Lebensmittel")
        service.updateTransaction(a.id, UpdateTransactionRequest(categoryId = food.id))
        service.updateTransaction(b.id, UpdateTransactionRequest(categoryId = category("Shopping").id))

        service.updateTransaction(a.id, UpdateTransactionRequest(categoryId = food.id, note = "Notiz"))

        pullEmail("netto-single", 3)
        assertEquals(category("Shopping").id, service.transactions().maxBy { it.id }.categoryId)
    }

    @Test
    fun theMerchantCategoryKeysOnTheExactMerchantString() = kontorTest {
        rule()
        pullEmail("netto-single")
        service.updateTransaction(service.transactions().single().id, UpdateTransactionRequest(categoryId = category("Lebensmittel").id))

        pullEmail("markt-variant")

        val variant = service.transactions().single { it.merchant == "Markt Beispiel." }
        assertNull(variant.categoryId)
    }

    @Test
    fun everyLineOfAMultiLineEmailGetsItsOwnMerchantsCategory() = kontorTest {
        rule()
        pullEmail("netto-single")
        val food = category("Lebensmittel")
        service.updateTransaction(service.transactions().single().id, UpdateTransactionRequest(categoryId = food.id))

        pullEmail("multi-line")

        val byMerchant = service.transactions().associate { it.merchant to it.categoryId }
        assertEquals(food.id, byMerchant["Markt Beispiel"])
        assertNull(byMerchant["Bäckerei Muster"])
        assertNull(byMerchant["Erstattung Versand GmbH"])
    }

    @Test
    fun theMerchantCategorySurvivesARestart() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runKontor(file) {
                rule()
                pullEmail("netto-single", 1)
                service.updateTransaction(service.transactions().single().id, UpdateTransactionRequest(categoryId = category("Lebensmittel").id))
            }
            runKontor(file) {
                pullEmail("netto-single", 2)
                assertEquals(category("Lebensmittel").id, service.transactions().maxBy { it.id }.categoryId)
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun theListShowsEveryMerchantCategoryByMerchant() = kontorTest {
        val food = category("Lebensmittel")
        val shopping = category("Shopping")
        service.updateTransaction(manual("zeitung am Eck").id, UpdateTransactionRequest(categoryId = shopping.id))
        service.updateTransaction(manual("Markt Beispiel").id, UpdateTransactionRequest(categoryId = food.id))
        manual("Ohne Wahl")

        assertEquals(
            listOf(MerchantCategory("Markt Beispiel", food.id), MerchantCategory("zeitung am Eck", shopping.id)),
            service.merchantCategories(),
        )
    }

    @Test
    fun theListIsInGermanAlphabeticalOrder() = kontorTest {
        val food = category("Lebensmittel")
        listOf("dm-drogerie markt", "BVG", "DB Fernverkehr", "Bäckerei Schmidt", "apotheke am Markt").forEach {
            service.updateTransaction(manual(it).id, UpdateTransactionRequest(categoryId = food.id))
        }

        assertEquals(
            listOf("apotheke am Markt", "Bäckerei Schmidt", "BVG", "DB Fernverkehr", "dm-drogerie markt"),
            service.merchantCategories().map { it.merchant },
        )
    }

    @Test
    fun changingAnEntryAppliesToNewImports() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val first = service.transactions().single()
        service.updateTransaction(first.id, UpdateTransactionRequest(categoryId = category("Lebensmittel").id))

        service.changeMerchantCategory("Markt Beispiel", category("Shopping").id)
        pullEmail("netto-single", 2)

        assertEquals(listOf(MerchantCategory("Markt Beispiel", category("Shopping").id)), service.merchantCategories())
        val (old, new) = service.transactions().sortedBy { it.id }
        assertEquals(category("Lebensmittel").id, old.categoryId)
        assertEquals(category("Shopping").id, new.categoryId)
    }

    @Test
    fun removingAnEntryLeavesNewImportsUncategorized() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val food = category("Lebensmittel")
        service.updateTransaction(service.transactions().single().id, UpdateTransactionRequest(categoryId = food.id))

        service.removeMerchantCategory("Markt Beispiel")
        pullEmail("netto-single", 2)

        assertEquals(emptyList(), service.merchantCategories())
        assertEquals(listOf(food.id, null), service.transactions().sortedBy { it.id }.map { it.categoryId })
    }

    @Test
    fun unknownMerchantCategoryEntriesAreNotFound() = kontorTest {
        service.updateTransaction(manual("Markt Beispiel").id, UpdateTransactionRequest(categoryId = category("Lebensmittel").id))

        assertKontorError(KontorErrorKind.NOT_FOUND) { service.changeMerchantCategory("Unbekannt", category("Shopping").id) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.changeMerchantCategory("Markt Beispiel", 9999) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.removeMerchantCategory("Unbekannt") }
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.removeMerchantCategory("") }
        assertEquals(listOf(MerchantCategory("Markt Beispiel", category("Lebensmittel").id)), service.merchantCategories())
    }
}
