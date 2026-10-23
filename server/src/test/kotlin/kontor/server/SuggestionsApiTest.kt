package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.CategoryDto
import kontor.shared.ConfirmSuggestionRequest
import kontor.shared.ImportRuleRequest
import kontor.shared.SelectorType
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The Category Suggestion flow through the HTTP API, with a scripted fake Suggester and the fake Mailbox. */
class SuggestionsApiTest {
    private val arrived = Instant.parse("2026-03-13T09:15:00Z")
    private val label = "Sparkasse"

    private suspend fun TestKontor.categories(): List<CategoryDto> = client.get("/api/categories").body()
    private suspend fun TestKontor.category(name: String) = categories().single { it.name == name }
    private suspend fun TestKontor.transactions(): List<TransactionDto> = client.get("/api/transactions").body()
    private suspend fun TestKontor.status(): StatusDto = client.get("/api/status").body()
    private suspend fun TestKontor.suggestions(): List<TransactionDto> = client.get("/api/suggestions").body()

    private suspend fun TestKontor.rule() {
        val giro = client.get("/api/accounts").body<List<AccountDto>>().single { it.name == "Giro" }
        client.post("/api/import-rules") {
            contentType(ContentType.Application.Json)
            setBody(ImportRuleRequest(SelectorType.LABEL, label, giro.id, LocalDate(2026, 3, 1)))
        }
    }

    /** Puts [fixture] into the Mailbox as a new email and pulls. */
    private suspend fun TestKontor.pullEmail(fixture: String, n: Int = 1) {
        mailbox.add(fixture, arrived, labels = setOf(label), messageId = "<$fixture-$n@test>")
        client.post("/api/pull")
    }

    private suspend fun TestKontor.update(id: Long, categoryId: Long?, note: String? = null) =
        client.put("/api/transactions/$id") {
            contentType(ContentType.Application.Json)
            setBody(UpdateTransactionRequest(categoryId = categoryId, note = note))
        }

    private suspend fun TestKontor.confirm(id: Long, categoryId: Long): HttpResponse =
        client.post("/api/suggestions/$id/confirm") {
            contentType(ContentType.Application.Json)
            setBody(ConfirmSuggestionRequest(categoryId))
        }

    private suspend fun await(what: String, until: suspend () -> Boolean) {
        repeat(600) {
            if (until()) return
            delay(10.milliseconds)
        }
        throw AssertionError("Timed out waiting for: $what")
    }

    private suspend fun TestKontor.awaitIdle() = await("no suggestions pending") { status().suggestionsPending == 0 }

    // --- applying a suggestion -------------------------------------------------------------------------------------

    @Test
    fun aSuggestedCategoryIsAppliedRightAwayAndMarkedAsVorschlag() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")

        pullEmail("netto-single")
        awaitIdle()

        val tx = transactions().single()
        assertEquals(category("Lebensmittel").id, tx.categoryId)
        assertTrue(tx.suggested)
        assertEquals(listOf(FakeSuggester.Call("Markt Beispiel", categories().map { it.name })), suggester.calls.toList())
        assertEquals(listOf(tx), suggestions())
        assertEquals(1, status().suggestionsUnconfirmed)
    }

    @Test
    fun anUnknownAnswerLeavesTheTransactionUncategorizedAndIsNotAskedAgain() = kontorTest {
        rule()

        pullEmail("netto-single")
        awaitIdle()
        delay(100.milliseconds)

        val tx = transactions().single()
        assertNull(tx.categoryId)
        assertFalse(tx.suggested)
        assertEquals(emptyList(), suggestions())
        assertEquals(1, suggester.calls.size)
    }

    @Test
    fun anAnswerThatIsNotAKnownCategoryIsTreatedAsUnknown() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Haustiere")

        pullEmail("netto-single")
        awaitIdle()

        assertNull(transactions().single().categoryId)
    }

    @Test
    fun aMerchantWithAMerchantCategoryIsNeverSentToTheSuggester() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        pullEmail("netto-single", 1)
        awaitIdle()
        confirm(transactions().single().id, category("Lebensmittel").id)

        // multi-line has Markt Beispiel again, plus two Merchants without a Merchant Category.
        pullEmail("multi-line", 2)
        awaitIdle()

        assertEquals(1, suggester.callsFor("Markt Beispiel"))
        assertEquals(1, suggester.callsFor("Bäckerei Muster"))
        val markt = transactions().filter { it.merchant == "Markt Beispiel" }
        assertEquals(listOf(category("Lebensmittel").id, category("Lebensmittel").id), markt.map { it.categoryId })
        assertEquals(listOf(false, false), markt.map { it.suggested })
    }

    @Test
    fun oneCallPerMerchantIsAppliedToAllItsPendingTransactions() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        val gate = CountDownLatch(1)
        suggester.gate = gate

        pullEmail("netto-single", 1)
        await("the first call") { suggester.calls.size == 1 }
        pullEmail("netto-single", 2) // arrives while the model is still thinking about the first
        assertEquals(2, transactions().size)
        gate.countDown()
        awaitIdle()

        assertEquals(1, suggester.calls.size)
        assertEquals(listOf(true, true), transactions().map { it.suggested })
        assertEquals(2, suggestions().size)
    }

    @Test
    fun pendingSuggestionsAreCountedPerMerchantAndPullsAreNotBlocked() = kontorTest {
        rule()
        val gate = CountDownLatch(1)
        suggester.gate = gate

        pullEmail("multi-line", 1) // returns although the Suggester is stuck on its first call
        await("the first call") { suggester.calls.size == 1 }

        assertEquals(3, status().suggestionsPending)
        gate.countDown()
        awaitIdle()
        assertEquals(3, suggester.calls.size)
    }

    // --- confirming and changing ----------------------------------------------------------------------------------------

    @Test
    fun confirmingAVorschlagSetsTheMerchantCategoryForLaterTransactions() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        pullEmail("netto-single", 1)
        awaitIdle()
        val food = category("Lebensmittel")

        val response = confirm(transactions().single().id, food.id)

        assertEquals(HttpStatusCode.OK, response.status)
        assertFalse(response.body<TransactionDto>().suggested)
        assertEquals(emptyList(), suggestions())
        assertEquals(0, status().suggestionsUnconfirmed)
        pullEmail("netto-single", 2)
        awaitIdle()
        val later = transactions().maxBy { it.id }
        assertEquals(food.id, later.categoryId)
        assertFalse(later.suggested)
        assertEquals(1, suggester.calls.size)
    }

    @Test
    fun changingAVorschlagSetsThatCategoryAsMerchantCategory() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        pullEmail("netto-single", 1)
        awaitIdle()
        val shopping = category("Shopping")

        confirm(transactions().single().id, shopping.id)

        assertEquals(shopping.id, transactions().single().categoryId)
        pullEmail("netto-single", 2)
        assertEquals(shopping.id, transactions().maxBy { it.id }.categoryId)
        assertEquals(1, suggester.calls.size)
    }

    @Test
    fun confirmingOneVorschlagSettlesTheOtherVorschlaegeOfTheMerchant() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        pullEmail("netto-single", 1)
        pullEmail("netto-single", 2)
        awaitIdle()
        val shopping = category("Shopping")

        confirm(suggestions().first().id, shopping.id)

        assertEquals(listOf(shopping.id, shopping.id), transactions().map { it.categoryId })
        assertEquals(listOf(false, false), transactions().map { it.suggested })
        assertEquals(emptyList(), suggestions())
    }

    @Test
    fun theOrdinaryEditPathSettlesAVorschlagToo() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        pullEmail("netto-single", 1)
        awaitIdle()
        val tx = transactions().single()

        // Saving the unchanged Category is a confirmation.
        val saved = update(tx.id, tx.categoryId).body<TransactionDto>()

        assertFalse(saved.suggested)
        pullEmail("netto-single", 2)
        assertEquals(tx.categoryId, transactions().maxBy { it.id }.categoryId)
        assertEquals(1, suggester.calls.size)
    }

    @Test
    fun confirmingATransactionThatIsNoVorschlagIsRejected() = kontorTest {
        rule()
        pullEmail("netto-single") // unknown: stays uncategorized, no Vorschlag
        awaitIdle()

        assertEquals(HttpStatusCode.Conflict, confirm(transactions().single().id, category("Lebensmittel").id).status)
        assertEquals(HttpStatusCode.NotFound, confirm(9999, category("Lebensmittel").id).status)
        assertEquals(HttpStatusCode.NotFound, confirm(transactions().single().id, 9999).status)
    }

    @Test
    fun deletingACategoryDropsItsVorschlaege() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        pullEmail("netto-single")
        awaitIdle()

        client.delete("/api/categories/${category("Lebensmittel").id}")

        val tx = transactions().single()
        assertNull(tx.categoryId)
        assertFalse(tx.suggested)
        assertEquals(emptyList(), suggestions())
    }

    // --- the owner wins ------------------------------------------------------------------------------------------------

    @Test
    fun anOwnerChoiceWinsOverALateArrivingSuggestion() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        val gate = CountDownLatch(1)
        suggester.gate = gate
        pullEmail("netto-single", 1)
        await("the call") { suggester.calls.size == 1 }
        val shopping = category("Shopping")

        update(transactions().single().id, shopping.id)
        gate.countDown()
        awaitIdle()
        delay(100.milliseconds)

        val tx = transactions().single()
        assertEquals(shopping.id, tx.categoryId)
        assertFalse(tx.suggested)
        // ...and the Merchant Category is the owner's too.
        pullEmail("netto-single", 2)
        assertEquals(shopping.id, transactions().maxBy { it.id }.categoryId)
    }

    @Test
    fun aMerchantCategoryChosenMeanwhileWinsOverTheLateSuggestion() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        val gate = CountDownLatch(1)
        suggester.gate = gate
        pullEmail("netto-single", 1)
        await("the call") { suggester.calls.size == 1 }
        val shopping = category("Shopping")

        // Another Transaction of the same Merchant is categorized by hand while the first is still being asked about.
        pullEmail("netto-single", 2)
        update(transactions().maxBy { it.id }.id, shopping.id)
        gate.countDown()
        awaitIdle()

        assertEquals(listOf(shopping.id, shopping.id), transactions().map { it.categoryId })
        assertEquals(listOf(false, false), transactions().map { it.suggested })
    }

    // --- failures -----------------------------------------------------------------------------------------------------

    @Test
    fun aSuggesterFailureLeavesTheTransactionUncategorizedAndRetriesLater() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        suggester.failure = RuntimeException("Ollama nicht erreichbar")

        pullEmail("netto-single")
        await("the failed call") { suggester.calls.size == 1 && status().suggestionsError != null }
        delay(150.milliseconds) // a worker spinning on the failure would have called again by now

        assertEquals(1, suggester.calls.size)
        assertNull(transactions().single().categoryId)
        assertEquals(1, status().suggestionsPending)
        assertNotNull(status().suggestionsRetryAt)
        assertTrue(status().suggestionsError!!.contains("Ollama nicht erreichbar"))

        suggester.failure = null
        clock.now += 31.seconds
        awaitIdle()

        assertEquals(2, suggester.calls.size)
        assertTrue(transactions().single().suggested)
        assertNull(status().suggestionsError)
        assertNull(status().suggestionsRetryAt)
    }

    @Test
    fun retriesBackOffUpToFifteenMinutesAndNeverGiveUp() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        suggester.failure = RuntimeException("Ollama nicht erreichbar")

        pullEmail("netto-single")
        // Attempt n+1 is due after 30 s * 2^(n-1), capped at 15 minutes, for as long as it takes.
        val waits = listOf(30, 60, 120, 240, 480, 900, 900)
        waits.forEachIndexed { i, seconds ->
            await("attempt ${i + 1}") { suggester.calls.size == i + 1 && status().suggestionsRetryAt.let { it != null && it > clock.now } }
            clock.now += (seconds - 1).seconds
            delay(60.milliseconds)
            assertEquals(i + 1, suggester.calls.size, "retry came before its backoff of $seconds s")
            val waiting = status()
            assertEquals(1, waiting.suggestionsPending, "the Merchant is still waiting after ${i + 1} failures")
            assertTrue(waiting.suggestionsError!!.contains("Ollama nicht erreichbar"))
            clock.now += 1.seconds
        }

        // The Suggester comes back: the next retry succeeds.
        await("attempt ${waits.size + 1}") { suggester.calls.size == waits.size + 1 && status().suggestionsRetryAt != null }
        suggester.failure = null
        clock.now += 900.seconds
        awaitIdle()

        assertEquals(waits.size + 2, suggester.calls.size)
        assertTrue(transactions().single().suggested)
        assertEquals(category("Lebensmittel").id, transactions().single().categoryId)
        assertNull(status().suggestionsError)
    }

    @Test
    fun oneFailingMerchantDoesNotHoldBackTheOthers() = kontorTest {
        rule()
        suggester.answer("Bäckerei Muster", "Lebensmittel")
        suggester.failure = RuntimeException("kaputt")
        pullEmail("multi-line")
        await("every Merchant tried") { suggester.calls.size == 3 }

        suggester.failure = null
        clock.now += 31.seconds
        awaitIdle()

        assertEquals(setOf("Bäckerei Muster"), suggestions().map { it.merchant }.toSet())
    }

    // --- without a Suggester ------------------------------------------------------------------------------------------

    @Test
    fun withoutASuggesterNothingIsQueuedForALaterOne() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runServer(file, withSuggester = false) {
                rule()
                pullEmail("netto-single")
            }
            val later = FakeSuggester()
            runServer(file, suggester = later) {
                delay(100.milliseconds) // a queued Merchant would have been asked by now
                assertEquals(0, status().suggestionsPending)
            }
            assertEquals(emptyList(), later.calls.toList())
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun aRunWithoutASuggesterDropsWhatAnEarlierRunLeftQueued() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            val failing = FakeSuggester().apply { failure = RuntimeException("Ollama nicht erreichbar") }
            runServer(file, suggester = failing) {
                rule()
                pullEmail("netto-single")
                await("the failed call") { status().suggestionsError != null }
                assertEquals(1, status().suggestionsPending)
            }
            runServer(file, withSuggester = false) {}
            val later = FakeSuggester()
            runServer(file, suggester = later) {
                delay(100.milliseconds)
                assertEquals(0, status().suggestionsPending)
                assertNull(transactions().single().categoryId)
            }
            assertEquals(emptyList(), later.calls.toList())
        } finally {
            Files.deleteIfExists(file)
        }
    }

    // --- editing and deleting through the Umsätze routes ------------------------------------------------------------

    @Test
    fun deletingTransactionsWhileTheirSuggestionIsInFlightDoesNotStopTheWorker() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        val gate = CountDownLatch(1)
        suggester.gate = gate

        pullEmail("multi-line", 1)
        await("the first call") { suggester.calls.size == 1 }
        transactions().forEach { client.delete("/api/transactions/${it.id}") }
        gate.countDown()
        awaitIdle()
        assertEquals(emptyList(), transactions())
        assertEquals(emptyList(), suggestions())

        suggester.gate = null
        pullEmail("netto-single", 2)
        awaitIdle()
        assertTrue(transactions().single().suggested)
    }

    @Test
    fun deletingAVorschlagRemovesItFromTheList() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        pullEmail("netto-single", 1)
        awaitIdle()

        assertEquals(204, client.delete("/api/transactions/${transactions().single().id}").status.value)

        assertEquals(emptyList(), suggestions())
        assertEquals(0, status().suggestionsUnconfirmed)
    }

    @Test
    fun aNoteOnlySaveKeepsTheVorschlagAndSendingTheSameCategoryConfirmsIt() = kontorTest {
        rule()
        suggester.answer("Markt Beispiel", "Lebensmittel")
        pullEmail("netto-single", 1)
        awaitIdle()
        val tx = transactions().single()

        update(tx.id, categoryId = null, note = "Wocheneinkauf")
        assertTrue(transactions().single().suggested)
        assertEquals(category("Lebensmittel").id, transactions().single().categoryId)

        update(tx.id, category("Lebensmittel").id)
        assertFalse(transactions().single().suggested)
        assertEquals("Wocheneinkauf", transactions().single().note)
    }
}
