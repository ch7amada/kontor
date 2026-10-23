package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.CategoryDto
import kontor.shared.CategoryRequest
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.ImportRuleRequest
import kontor.shared.MerchantCategoryDto
import kontor.shared.MerchantCategoryRequest
import kontor.shared.SelectorType
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kotlinx.datetime.LocalDate
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/** Categories, the Category and note of a Transaction, and the Merchant Category, through the HTTP API. */
class CategoriesApiTest {
    private val arrived = Instant.parse("2026-03-13T09:15:00Z")
    private val label = "Sparkasse"

    private suspend fun TestKontor.categories(): List<CategoryDto> = client.get("/api/categories").body()
    private suspend fun TestKontor.category(name: String) = categories().single { it.name == name }
    private suspend fun TestKontor.transactions(): List<TransactionDto> = client.get("/api/transactions").body()
    private suspend fun TestKontor.accounts(): List<AccountDto> = client.get("/api/accounts").body()

    private suspend fun TestKontor.addCategory(name: String) = client.post("/api/categories") {
        contentType(ContentType.Application.Json)
        setBody(CategoryRequest(name))
    }

    private suspend fun TestKontor.rename(id: Long, name: String) = client.put("/api/categories/$id") {
        contentType(ContentType.Application.Json)
        setBody(CategoryRequest(name))
    }

    private suspend fun TestKontor.update(id: Long, categoryId: Long? = null, note: String? = null, clearCategory: Boolean = false) =
        client.put("/api/transactions/$id") {
            contentType(ContentType.Application.Json)
            setBody(UpdateTransactionRequest(categoryId = categoryId, note = note, clearCategory = clearCategory))
        }

    private suspend fun TestKontor.manual(merchant: String): TransactionDto =
        client.post("/api/transactions") {
            contentType(ContentType.Application.Json)
            setBody(
                CreateTransactionRequest(
                    accounts().single { it.name == "Bargeld" }.id, LocalDate(2026, 3, 12), 500, Direction.OUT, merchant,
                ),
            )
        }.body()

    private suspend fun TestKontor.rule() {
        client.post("/api/import-rules") {
            contentType(ContentType.Application.Json)
            setBody(ImportRuleRequest(SelectorType.LABEL, label, accounts().single { it.name == "Giro" }.id, LocalDate(2026, 3, 1)))
        }
    }

    /** Puts [fixture] into the Mailbox (as a new email if [n] differs) and pulls. */
    private suspend fun TestKontor.pullEmail(fixture: String, n: Int = 1) {
        mailbox.add(fixture, arrived, labels = setOf(label), messageId = "<$fixture-$n@test>")
        client.post("/api/pull")
    }

    // --- Categories --------------------------------------------------------------------------------------------

    @Test
    fun defaultCategoriesExistOnFirstStart() = kontorTest {
        assertEquals(
            listOf("Lebensmittel", "Restaurant", "Transport", "Shopping", "Abos", "Wohnen", "Gesundheit", "Einkommen", "Sonstiges"),
            categories().map { it.name },
        )
    }

    @Test
    fun deletedDefaultsAreNotSeededAgainOnRestart() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runServer(file) {
                categories().forEach { client.delete("/api/categories/${it.id}") }
                addCategory("Eigene")
            }
            runServer(file) { assertEquals(listOf("Eigene"), categories().map { it.name }) }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun categoriesCanBeAddedAndRenamed() = kontorTest {
        val created: CategoryDto = addCategory("  Haustier ").body()
        assertEquals("Haustier", created.name)

        val renamed = rename(created.id, "Tiere")
        assertEquals(HttpStatusCode.OK, renamed.status)
        assertEquals(CategoryDto(created.id, "Tiere"), renamed.body<CategoryDto>())
        assertEquals("Tiere", categories().last().name)
        assertEquals(10, categories().size)
    }

    @Test
    fun invalidCategoryNamesAreRejected() = kontorTest {
        assertEquals(HttpStatusCode.BadRequest, addCategory("   ").status)
        assertEquals(HttpStatusCode.Conflict, addCategory("lebensmittel").status)
        assertEquals(HttpStatusCode.Conflict, rename(category("Abos").id, "Wohnen").status)
        assertEquals(HttpStatusCode.NotFound, rename(9999, "X").status)
        assertEquals(9, categories().size)
    }

    @Test
    fun aCategoryMayBeRenamedToItsOwnNameInOtherCase() = kontorTest {
        assertEquals(HttpStatusCode.OK, rename(category("Abos").id, "ABOS").status)
        assertEquals(true, categories().any { it.name == "ABOS" })
    }

    @Test
    fun deletingACategoryLeavesItsTransactionsUncategorized() = kontorTest {
        val food = category("Lebensmittel")
        val tx = manual("Bäckerei")
        update(tx.id, categoryId = food.id)

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/categories/${food.id}").status)

        assertEquals(false, categories().any { it.id == food.id })
        val after = transactions().single()
        assertEquals(tx.id, after.id)
        assertNull(after.categoryId)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/categories/${food.id}").status)
    }

    @Test
    fun deletingACategoryRemovesItsMerchantCategoryEntries() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val food = category("Lebensmittel")
        update(transactions().single().id, food.id)
        client.delete("/api/categories/${food.id}")

        pullEmail("netto-single", 2)

        assertEquals(setOf(null), transactions().map { it.categoryId }.toSet())
    }

    // --- Category and note on a Transaction --------------------------------------------------------------------

    @Test
    fun aTransactionsCategoryAndNoteCanBeSetAndCleared() = kontorTest {
        val tx = manual("Bäckerei")
        val food = category("Lebensmittel")

        val updated: TransactionDto = update(tx.id, food.id, "Brötchen").body()
        assertEquals(food.id, updated.categoryId)
        assertEquals("Brötchen", updated.note)
        assertEquals(updated, transactions().single())

        val cleared: TransactionDto = update(tx.id, note = "  ", clearCategory = true).body()
        assertNull(cleared.categoryId)
        assertNull(cleared.note)
    }

    @Test
    fun theNoteAndCategoryOfAnImportedTransactionAreEditable() = kontorTest {
        rule()
        pullEmail("netto-single")
        val imported = transactions().single()
        val food = category("Lebensmittel")

        update(imported.id, food.id, "Wocheneinkauf")

        assertEquals(imported.copy(categoryId = food.id, note = "Wocheneinkauf"), transactions().single())
    }

    @Test
    fun unknownTransactionOrCategoryIsNotFound() = kontorTest {
        val tx = manual("Bäckerei")
        assertEquals(HttpStatusCode.NotFound, update(9999, category("Abos").id).status)
        assertEquals(HttpStatusCode.NotFound, update(tx.id, categoryId = 9999).status)
        assertNull(transactions().single().categoryId)
    }

    // --- Merchant Category -------------------------------------------------------------------------------------

    @Test
    fun settingACategoryMakesItTheMerchantCategoryForNewImports() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val first = transactions().single()
        assertNull(first.categoryId)
        val food = category("Lebensmittel")
        update(first.id, food.id)

        pullEmail("netto-single", 2)

        assertEquals(listOf(food.id, food.id), transactions().sortedBy { it.id }.map { it.categoryId })
    }

    @Test
    fun aManualTransactionSetsTheMerchantCategoryToo() = kontorTest {
        rule()
        val food = category("Lebensmittel")
        update(manual("Markt Beispiel").id, food.id)

        pullEmail("netto-single")

        assertEquals(food.id, transactions().single { it.origin == kontor.shared.Origin.EMAIL }.categoryId)
    }

    @Test
    fun theLastCategoryChosenForAMerchantWins() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val id = transactions().single().id
        update(id, category("Lebensmittel").id)
        update(id, category("Shopping").id)

        pullEmail("netto-single", 2)

        assertEquals(category("Shopping").id, transactions().maxBy { it.id }.categoryId)
    }

    @Test
    fun savingOnlyANoteDoesNotChangeTheMerchantCategory() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        pullEmail("netto-single", 2)
        val (a, b) = transactions().sortedBy { it.id }
        val food = category("Lebensmittel")
        update(a.id, food.id)
        update(b.id, category("Shopping").id)

        // Re-saving a with its unchanged Category and a new note must not flip the map back to Lebensmittel.
        update(a.id, food.id, "Notiz")

        pullEmail("netto-single", 3)
        assertEquals(category("Shopping").id, transactions().maxBy { it.id }.categoryId)
    }

    @Test
    fun theMerchantCategoryKeysOnTheExactMerchantString() = kontorTest {
        rule()
        pullEmail("netto-single")
        update(transactions().single().id, category("Lebensmittel").id)

        pullEmail("markt-variant") // "Markt Beispiel." is a different Merchant string

        val variant = transactions().single { it.merchant == "Markt Beispiel." }
        assertNull(variant.categoryId)
    }

    @Test
    fun everyLineOfAMultiLineEmailGetsItsOwnMerchantsCategory() = kontorTest {
        rule()
        pullEmail("netto-single")
        val food = category("Lebensmittel")
        update(transactions().single().id, food.id)

        pullEmail("multi-line")

        val byMerchant = transactions().drop(0).associate { it.merchant to it.categoryId }
        assertEquals(food.id, byMerchant["Markt Beispiel"])
        assertNull(byMerchant["Bäckerei Muster"])
        assertNull(byMerchant["Erstattung Versand GmbH"])
    }

    @Test
    fun theMerchantCategorySurvivesARestart() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runServer(file) {
                rule()
                pullEmail("netto-single", 1)
                update(transactions().single().id, category("Lebensmittel").id)
            }
            runServer(file) {
                pullEmail("netto-single", 2)
                assertEquals(category("Lebensmittel").id, transactions().maxBy { it.id }.categoryId)
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    // --- The Merchant Category list ----------------------------------------------------------------------------

    private suspend fun TestKontor.merchantCategories(): List<MerchantCategoryDto> = client.get("/api/merchant-categories").body()

    private suspend fun TestKontor.changeMerchantCategory(merchant: String, categoryId: Long) = client.put("/api/merchant-categories") {
        contentType(ContentType.Application.Json)
        setBody(MerchantCategoryRequest(merchant, categoryId))
    }

    private suspend fun TestKontor.removeMerchantCategory(merchant: String) =
        client.delete("/api/merchant-categories") { parameter("merchant", merchant) }

    @Test
    fun theListShowsEveryMerchantCategoryByMerchant() = kontorTest {
        val food = category("Lebensmittel")
        val shopping = category("Shopping")
        update(manual("zeitung am Eck").id, shopping.id)
        update(manual("Markt Beispiel").id, food.id)
        manual("Ohne Wahl")

        assertEquals(
            listOf(MerchantCategoryDto("Markt Beispiel", food.id), MerchantCategoryDto("zeitung am Eck", shopping.id)),
            merchantCategories(),
        )
    }

    @Test
    fun theListIsInGermanAlphabeticalOrder() = kontorTest {
        val food = category("Lebensmittel")
        listOf("dm-drogerie markt", "BVG", "DB Fernverkehr", "Bäckerei Schmidt", "apotheke am Markt").forEach { update(manual(it).id, food.id) }

        // Umlauts sort with their base letter, and case does not matter.
        assertEquals(
            listOf("apotheke am Markt", "Bäckerei Schmidt", "BVG", "DB Fernverkehr", "dm-drogerie markt"),
            merchantCategories().map { it.merchant },
        )
    }

    @Test
    fun changingAnEntryAppliesToNewImports() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val first = transactions().single()
        update(first.id, category("Lebensmittel").id)

        assertEquals(HttpStatusCode.OK, changeMerchantCategory("Markt Beispiel", category("Shopping").id).status)
        pullEmail("netto-single", 2)

        assertEquals(listOf(MerchantCategoryDto("Markt Beispiel", category("Shopping").id)), merchantCategories())
        val (old, new) = transactions().sortedBy { it.id }
        assertEquals(category("Lebensmittel").id, old.categoryId) // existing Transactions keep their Category
        assertEquals(category("Shopping").id, new.categoryId)
    }

    @Test
    fun removingAnEntryLeavesNewImportsUncategorized() = kontorTest {
        rule()
        pullEmail("netto-single", 1)
        val food = category("Lebensmittel")
        update(transactions().single().id, food.id)

        assertEquals(HttpStatusCode.NoContent, removeMerchantCategory("Markt Beispiel").status)
        pullEmail("netto-single", 2)

        assertEquals(emptyList(), merchantCategories())
        assertEquals(listOf(food.id, null), transactions().sortedBy { it.id }.map { it.categoryId })
    }

    @Test
    fun unknownMerchantCategoryEntriesAreNotFound() = kontorTest {
        update(manual("Markt Beispiel").id, category("Lebensmittel").id)

        assertEquals(HttpStatusCode.NotFound, changeMerchantCategory("Unbekannt", category("Shopping").id).status)
        assertEquals(HttpStatusCode.NotFound, changeMerchantCategory("Markt Beispiel", 9999).status)
        assertEquals(HttpStatusCode.NotFound, removeMerchantCategory("Unbekannt").status)
        assertEquals(HttpStatusCode.BadRequest, client.delete("/api/merchant-categories").status)
        assertEquals(listOf(MerchantCategoryDto("Markt Beispiel", category("Lebensmittel").id)), merchantCategories())
    }
}
