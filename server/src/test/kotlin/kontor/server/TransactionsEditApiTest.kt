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
import kontor.shared.ApiError
import kontor.shared.CategoryDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.GapDto
import kontor.shared.GapState
import kontor.shared.ImportRuleDto
import kontor.shared.ImportRuleRequest
import kontor.shared.PullResultDto
import kontor.shared.SelectorType
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/** Editing and deleting Transactions through the HTTP API: manual vs imported, Merchant Category, Gaps, Pulls. */
class TransactionsEditApiTest {
    private val label = "Sparkasse"
    private val arrived = Instant.parse("2026-03-13T09:15:00Z")

    private suspend fun TestKontor.accounts(): List<AccountDto> = client.get("/api/accounts").body()
    private suspend fun TestKontor.account(name: String) = accounts().single { it.name == name }
    private suspend fun TestKontor.category(name: String) = client.get("/api/categories").body<List<CategoryDto>>().single { it.name == name }
    private suspend fun TestKontor.transactions(): List<TransactionDto> = client.get("/api/transactions").body()
    private suspend fun TestKontor.gaps(): List<GapDto> = client.get("/api/gaps").body()

    private suspend fun TestKontor.update(id: Long, request: UpdateTransactionRequest): HttpResponse =
        client.put("/api/transactions/$id") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }

    private suspend fun TestKontor.manual(
        account: String = "Bargeld",
        merchant: String = "Bäckerei Schmidt",
        cents: Long = 1250,
        direction: Direction = Direction.OUT,
        date: LocalDate = LocalDate(2026, 3, 12),
        note: String? = "Brötchen",
    ): TransactionDto = client.post("/api/transactions") {
        contentType(ContentType.Application.Json)
        setBody(CreateTransactionRequest(account(account).id, date, cents, direction, merchant, note))
    }.body()

    private suspend fun TestKontor.rule(selector: String = label, type: SelectorType = SelectorType.LABEL): ImportRuleDto =
        client.post("/api/import-rules") {
            contentType(ContentType.Application.Json)
            setBody(ImportRuleRequest(type, selector, account("Giro").id, LocalDate(2026, 3, 1)))
        }.body()

    private suspend fun TestKontor.pull(): PullResultDto = client.post("/api/pull").body()

    /** Imports the fixture as an email carrying [label] and returns the imported Transactions of that Pull. */
    private suspend fun TestKontor.importEmail(fixture: String, at: Instant = arrived): List<TransactionDto> {
        val before = transactions().map { it.id }.toSet()
        mailbox.add(fixture, at, labels = setOf(label))
        pull()
        return transactions().filter { it.id !in before }
    }

    private suspend fun HttpResponse.error(): ApiError = body()

    // --- Update semantics --------------------------------------------------------------------------------------

    @Test
    fun aManualTransactionCanBeEditedInEveryField() = kontorTest {
        val tx = manual()
        val giro = account("Giro")
        val food = category("Lebensmittel")

        val response = update(
            tx.id,
            UpdateTransactionRequest(
                accountId = giro.id,
                date = LocalDate(2026, 2, 1),
                amountCents = 999,
                direction = Direction.IN,
                merchant = "  Rewe  ",
                note = "Erstattung",
                categoryId = food.id,
            ),
        )

        assertEquals(HttpStatusCode.OK, response.status)
        val expected = tx.copy(
            accountId = giro.id,
            date = LocalDate(2026, 2, 1),
            amountCents = 999,
            direction = Direction.IN,
            merchant = "Rewe",
            note = "Erstattung",
            categoryId = food.id,
        )
        assertEquals(expected, response.body<TransactionDto>())
        assertEquals(listOf(expected), transactions())
    }

    @Test
    fun omittedFieldsStayUnchanged() = kontorTest {
        val food = category("Lebensmittel")
        val tx = manual()
        update(tx.id, UpdateTransactionRequest(categoryId = food.id))

        val response = update(tx.id, UpdateTransactionRequest(merchant = "Bäckerei Neu"))

        assertEquals(tx.copy(merchant = "Bäckerei Neu", categoryId = food.id), response.body<TransactionDto>())
    }

    @Test
    fun amountAndDirectionAreEditedIndependently() = kontorTest {
        val tx = manual(cents = 1250, direction = Direction.OUT)

        val newAmount: TransactionDto = update(tx.id, UpdateTransactionRequest(amountCents = 800)).body()
        assertEquals(-800, newAmount.amountCents)

        val flipped: TransactionDto = update(tx.id, UpdateTransactionRequest(direction = Direction.IN)).body()
        assertEquals(800, flipped.amountCents)
        assertEquals(Direction.IN, flipped.direction)
    }

    @Test
    fun theCategoryAndNoteCanBeClearedExplicitly() = kontorTest {
        val food = category("Lebensmittel")
        val tx = manual()
        update(tx.id, UpdateTransactionRequest(categoryId = food.id))

        val noteBlank: TransactionDto = update(tx.id, UpdateTransactionRequest(note = "   ")).body()
        assertNull(noteBlank.note)
        assertEquals(food.id, noteBlank.categoryId)

        val cleared: TransactionDto = update(tx.id, UpdateTransactionRequest(clearCategory = true)).body()
        assertNull(cleared.categoryId)
    }

    @Test
    fun choosingAndClearingACategoryInOneRequestIsRejected() = kontorTest {
        val food = category("Lebensmittel")
        val tx = manual()
        val response = update(tx.id, UpdateTransactionRequest(categoryId = food.id, clearCategory = true))
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(tx, transactions().single())
    }

    @Test
    fun invalidManualEditsAreRejectedAndChangeNothing() = kontorTest {
        val tx = manual()
        assertEquals(HttpStatusCode.BadRequest, update(tx.id, UpdateTransactionRequest(amountCents = 0)).status)
        assertEquals(HttpStatusCode.BadRequest, update(tx.id, UpdateTransactionRequest(amountCents = -5)).status)
        assertEquals(HttpStatusCode.BadRequest, update(tx.id, UpdateTransactionRequest(merchant = "  ")).status)
        assertEquals(HttpStatusCode.NotFound, update(tx.id, UpdateTransactionRequest(accountId = 9999)).status)
        // A valid date change in the same request must not be applied when another field is invalid.
        assertEquals(
            HttpStatusCode.BadRequest,
            update(tx.id, UpdateTransactionRequest(date = LocalDate(2020, 1, 1), amountCents = 0)).status,
        )
        assertEquals(tx, transactions().single())
    }

    @Test
    fun aMalformedDateOrAmountIsABadRequest() = kontorTest {
        val tx = manual()
        for (body in listOf("""{"date":"12.03.2026"}""", """{"amountCents":12.5}""", """{"direction":"SIDEWAYS"}""")) {
            val response = client.put("/api/transactions/${tx.id}") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
        }
        assertEquals(tx, transactions().single())
    }

    // --- Merchant Category learning ----------------------------------------------------------------------------

    @Test
    fun aCategoryChosenWhileRenamingTheMerchantIsLearnedForTheNewMerchant() = kontorTest {
        rule()
        val food = category("Lebensmittel")
        val tx = manual(merchant = "Markt Beispiel")
        update(tx.id, UpdateTransactionRequest(merchant = "Markt Beispiel.", categoryId = food.id))

        // The next import of the variant spelling starts with the learned Category; the old spelling does not.
        val imported = importEmail("markt-variant")
        assertEquals(listOf(food.id), imported.map { it.categoryId })
        val exact = importEmail("netto-single", Instant.parse("2026-03-14T09:15:00Z"))
        assertNull(exact.single().categoryId)
    }

    @Test
    fun renamingTheMerchantWithoutChoosingACategoryLearnsNothing() = kontorTest {
        rule()
        val food = category("Lebensmittel")
        val tx = manual(merchant = "Anderer Laden")
        update(tx.id, UpdateTransactionRequest(categoryId = food.id))
        update(tx.id, UpdateTransactionRequest(merchant = "Markt Beispiel"))

        assertNull(importEmail("netto-single").single().categoryId)
    }

    // --- Imported Transactions -----------------------------------------------------------------------------------

    @Test
    fun anImportedTransactionAcceptsCategoryAndNoteOnly() = kontorTest {
        rule()
        val imported = importEmail("netto-single").single()
        val food = category("Lebensmittel")

        val response = update(imported.id, UpdateTransactionRequest(categoryId = food.id, note = "Wocheneinkauf"))

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(imported.copy(categoryId = food.id, note = "Wocheneinkauf"), transactions().single())
    }

    @Test
    fun theServerRejectsEditsOfBankFactsOfAnImportedTransaction() = kontorTest {
        rule()
        val imported = importEmail("netto-single").single()
        val bargeld = account("Bargeld")
        val edits = mapOf(
            "amountCents" to UpdateTransactionRequest(amountCents = 1),
            "direction" to UpdateTransactionRequest(direction = Direction.IN),
            "date" to UpdateTransactionRequest(date = LocalDate(2026, 1, 1)),
            "merchant" to UpdateTransactionRequest(merchant = "Anders"),
            "accountId" to UpdateTransactionRequest(accountId = bargeld.id),
        )
        for ((field, request) in edits) {
            val response = update(imported.id, request)
            assertEquals(HttpStatusCode.UnprocessableEntity, response.status, field)
            val error = response.error()
            assertEquals("imported_field_locked", error.code, field)
            assertEquals(true, error.message.isNotBlank(), field)
        }
        assertEquals(listOf(imported), transactions())
    }

    @Test
    fun aRejectedEditOfAnImportedTransactionDoesNotApplyItsCategoryOrNote() = kontorTest {
        rule()
        val imported = importEmail("netto-single").single()
        val response = update(imported.id, UpdateTransactionRequest(categoryId = category("Abos").id, note = "x", merchant = "Anders"))
        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals(listOf(imported), transactions())
    }

    @Test
    fun resendingTheUnchangedBankFactsOfAnImportedTransactionIsFine() = kontorTest {
        rule()
        val imported = importEmail("netto-single").single()
        val food = category("Lebensmittel")
        val response = update(
            imported.id,
            UpdateTransactionRequest(
                accountId = imported.accountId,
                date = imported.date,
                amountCents = -imported.amountCents,
                direction = imported.direction,
                merchant = imported.merchant,
                categoryId = food.id,
            ),
        )
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(imported.copy(categoryId = food.id), transactions().single())
    }

    // --- Delete ------------------------------------------------------------------------------------------------

    @Test
    fun aManualTransactionCanBeDeletedPermanently() = kontorTest {
        val keep = manual(merchant = "Bleibt")
        val drop = manual(merchant = "Weg")

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/transactions/${drop.id}").status)

        assertEquals(listOf(keep), transactions())
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/transactions/${drop.id}").status)
        assertEquals(HttpStatusCode.NotFound, update(drop.id, UpdateTransactionRequest(note = "x")).status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/transactions/9999").status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/transactions/abc").status)
    }

    @Test
    fun aDeletedImportedTransactionNeverReappearsOnLaterPulls() = kontorTest {
        rule()
        val imported = importEmail("netto-single").single()

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/transactions/${imported.id}").status)
        assertEquals(emptyList(), transactions())

        // Repeated Pulls: the email is still in the Mailbox, but its Message-ID is recorded.
        repeat(3) {
            assertEquals(PullResultDto(newEmails = 0, transactions = 0), pull())
            assertEquals(emptyList(), transactions())
        }
        // It also stays out of Review, and a second rule matching the same email does not bring it back either.
        rule("kontowecker@sparkasse.de", SelectorType.SENDER)
        assertEquals(PullResultDto(newEmails = 0, transactions = 0), pull())
        assertEquals(emptyList(), transactions())
        assertEquals(0, client.get("/api/status").body<StatusDto>().mailbox.reviewCount)
        assertEquals(true, "Kontor/Imported" in mailbox.labelsOf(netto()))
    }

    private fun TestKontor.netto(): String = "<netto-single-0001@kontowecker.sparkasse.de>"

    @Test
    fun deletingOneLineOfAMultiLineEmailKeepsTheOthersAndTheDeletedOneStaysGoneAfterNewEmails() = kontorTest {
        rule()
        val lines = importEmail("multi-line")
        assertEquals(3, lines.size)
        val dropped = lines.first { it.merchant == "Bäckerei Muster" }

        client.delete("/api/transactions/${dropped.id}")
        importEmail("saldo-4", Instant.parse("2026-03-14T09:00:00Z"))
        pull()

        val merchants = transactions().map { it.merchant }
        assertEquals(false, "Bäckerei Muster" in merchants)
        assertEquals(setOf("Markt Beispiel", "Erstattung Versand GmbH", "Muster Arbeitgeber GmbH"), merchants.toSet())
    }

    @Test
    fun deletingAnImportRuleKeepsItsTransactions() = kontorTest {
        val rule = rule()
        val imported = importEmail("multi-line")
        val manual = manual()

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/import-rules/${rule.id}").status)

        assertEquals((imported + manual).map { it.id }.sorted(), transactions().map { it.id }.sorted())
        // ...and a later Pull without rules neither removes nor duplicates anything.
        pull()
        assertEquals(imported.size + 1, transactions().size)
    }

    // --- Gaps ------------------------------------------------------------------------------------------------------

    /** saldo-1 and saldo-3 arrive, saldo-2 (-10,00) is missing: an open Gap of -1.000 cents on Giro. */
    private suspend fun TestKontor.openGap(): GapDto {
        rule()
        mailbox.add("saldo-1", Instant.parse("2026-03-10T09:00:00Z"), labels = setOf(label))
        mailbox.add("saldo-3", Instant.parse("2026-03-12T09:00:00Z"), labels = setOf(label))
        pull()
        return gaps().single().also { assertEquals(GapState.OPEN, it.state) }
    }

    @Test
    fun deletingTheManualTransactionThatFilledAGapReopensTheGap() = kontorTest {
        val gap = openGap()
        val filler = manual(account = "Giro", cents = 1000, merchant = "Nachtrag", date = LocalDate(2026, 3, 11))
        assertEquals(GapState.FILLED, gaps().single().state)

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/transactions/${filler.id}").status)

        val reopened = gaps().single()
        assertEquals(gap.id, reopened.id)
        assertEquals(GapState.OPEN, reopened.state)
        assertNull(reopened.resolvedAt)
        assertEquals(listOf(reopened), client.get("/api/overview").body<kontor.shared.OverviewDto>().openGaps)
    }

    @Test
    fun editingAFillingTransactionToAnotherAmountReopensTheGapUntilItMatchesAgain() = kontorTest {
        openGap()
        val filler = manual(account = "Giro", cents = 1000, merchant = "Nachtrag")
        assertEquals(GapState.FILLED, gaps().single().state)

        update(filler.id, UpdateTransactionRequest(amountCents = 900))
        assertEquals(GapState.OPEN, gaps().single().state)

        update(filler.id, UpdateTransactionRequest(amountCents = 1000))
        assertEquals(GapState.FILLED, gaps().single().state)
    }

    @Test
    fun editingOnlyTheNoteOrDateOfAFillingTransactionKeepsTheGapFilled() = kontorTest {
        openGap()
        val filler = manual(account = "Giro", cents = 1000, merchant = "Nachtrag")
        update(filler.id, UpdateTransactionRequest(note = "Bar bezahlt", date = LocalDate(2026, 3, 11)))
        assertEquals(GapState.FILLED, gaps().single().state)
    }

    @Test
    fun movingAFillingTransactionToAnotherAccountReopensTheGap() = kontorTest {
        openGap()
        val filler = manual(account = "Giro", cents = 1000, merchant = "Nachtrag")
        update(filler.id, UpdateTransactionRequest(accountId = account("Bargeld").id))
        assertEquals(GapState.OPEN, gaps().single().state)
    }

    @Test
    fun editingAManualTransactionToTheMissingAmountFillsAnOpenGap() = kontorTest {
        openGap()
        val tx = manual(account = "Giro", cents = 777, merchant = "Nachtrag")
        assertEquals(GapState.OPEN, gaps().single().state)

        update(tx.id, UpdateTransactionRequest(amountCents = 1000))

        assertEquals(GapState.FILLED, gaps().single().state)
    }

    @Test
    fun anAcknowledgedGapStaysAcknowledgedWhenManualTransactionsChange() = kontorTest {
        val gap = openGap()
        client.post("/api/gaps/${gap.id}/acknowledge")
        val tx = manual(account = "Giro", cents = 1000, merchant = "Nachtrag")
        client.delete("/api/transactions/${tx.id}")
        assertEquals(GapState.ACKNOWLEDGED, gaps().single().state)
    }
}
