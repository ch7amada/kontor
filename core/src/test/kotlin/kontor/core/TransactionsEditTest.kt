package kontor.core

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class TransactionsEditTest {
    private val label = "Sparkasse"
    private val arrived = Instant.parse("2026-03-13T09:15:00Z")

    private fun TestKontor.account(name: String) = service.accounts().single { it.name == name }
    private fun TestKontor.category(name: String) = service.categories().single { it.name == name }

    private fun TestKontor.manual(
        account: String = "Bargeld",
        merchant: String = "Bäckerei Schmidt",
        cents: Long = 1250,
        direction: Direction = Direction.OUT,
        date: LocalDate = LocalDate(2026, 3, 12),
        note: String? = "Brötchen",
    ): Transaction = service.createTransaction(
        CreateTransactionRequest(account(account).id, date, cents, direction, merchant, note),
    )

    private fun TestKontor.rule(selector: String = label, type: SelectorType = SelectorType.LABEL): ImportRule =
        service.createImportRule(ImportRuleRequest(type, selector, account("Giro").id, LocalDate(2026, 3, 1)))

    private suspend fun TestKontor.importEmail(fixture: String, at: Instant = arrived): List<Transaction> {
        val before = service.transactions().map { it.id }.toSet()
        mailbox.add(fixture, at, labels = setOf(label))
        service.pull()
        return service.transactions().filter { it.id !in before }
    }

    @Test
    fun aManualTransactionCanBeEditedInEveryField() = kontorTest {
        val tx = manual()
        val giro = account("Giro")
        val food = category("Lebensmittel")

        val updated = service.updateTransaction(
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

        val expected = tx.copy(
            accountId = giro.id,
            date = LocalDate(2026, 2, 1),
            amountCents = 999,
            direction = Direction.IN,
            merchant = "Rewe",
            note = "Erstattung",
            categoryId = food.id,
        )
        assertEquals(expected, updated)
        assertEquals(listOf(expected), service.transactions())
    }

    @Test
    fun omittedFieldsStayUnchanged() = kontorTest {
        val food = category("Lebensmittel")
        val tx = manual()
        service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = food.id))

        val updated = service.updateTransaction(tx.id, UpdateTransactionRequest(merchant = "Bäckerei Neu"))

        assertEquals(tx.copy(merchant = "Bäckerei Neu", categoryId = food.id), updated)
    }

    @Test
    fun amountAndDirectionAreEditedIndependently() = kontorTest {
        val tx = manual(cents = 1250, direction = Direction.OUT)

        val newAmount = service.updateTransaction(tx.id, UpdateTransactionRequest(amountCents = 800))
        assertEquals(-800, newAmount.amountCents)

        val flipped = service.updateTransaction(tx.id, UpdateTransactionRequest(direction = Direction.IN))
        assertEquals(800, flipped.amountCents)
        assertEquals(Direction.IN, flipped.direction)
    }

    @Test
    fun theCategoryAndNoteCanBeClearedExplicitly() = kontorTest {
        val food = category("Lebensmittel")
        val tx = manual()
        service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = food.id))

        val noteBlank = service.updateTransaction(tx.id, UpdateTransactionRequest(note = "   "))
        assertNull(noteBlank.note)
        assertEquals(food.id, noteBlank.categoryId)

        val cleared = service.updateTransaction(tx.id, UpdateTransactionRequest(clearCategory = true))
        assertNull(cleared.categoryId)
    }

    @Test
    fun choosingAndClearingACategoryInOneRequestIsRejected() = kontorTest {
        val food = category("Lebensmittel")
        val tx = manual()
        assertKontorError(KontorErrorKind.BAD_REQUEST) {
            service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = food.id, clearCategory = true))
        }
        assertEquals(tx, service.transactions().single())
    }

    @Test
    fun invalidManualEditsAreRejectedAndChangeNothing() = kontorTest {
        val tx = manual()
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.updateTransaction(tx.id, UpdateTransactionRequest(amountCents = 0)) }
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.updateTransaction(tx.id, UpdateTransactionRequest(amountCents = -5)) }
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.updateTransaction(tx.id, UpdateTransactionRequest(merchant = "  ")) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.updateTransaction(tx.id, UpdateTransactionRequest(accountId = 9999)) }
        assertKontorError(KontorErrorKind.BAD_REQUEST) {
            service.updateTransaction(tx.id, UpdateTransactionRequest(date = LocalDate(2020, 1, 1), amountCents = 0))
        }
        assertEquals(tx, service.transactions().single())
    }

    @Test
    fun aCategoryChosenWhileRenamingTheMerchantIsLearnedForTheNewMerchant() = kontorTest {
        rule()
        val food = category("Lebensmittel")
        val tx = manual(merchant = "Markt Beispiel")
        service.updateTransaction(tx.id, UpdateTransactionRequest(merchant = "Markt Beispiel.", categoryId = food.id))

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
        service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = food.id))
        service.updateTransaction(tx.id, UpdateTransactionRequest(merchant = "Markt Beispiel"))

        assertNull(importEmail("netto-single").single().categoryId)
    }

    @Test
    fun anImportedTransactionAcceptsCategoryAndNoteOnly() = kontorTest {
        rule()
        val imported = importEmail("netto-single").single()
        val food = category("Lebensmittel")

        service.updateTransaction(imported.id, UpdateTransactionRequest(categoryId = food.id, note = "Wocheneinkauf"))

        assertEquals(imported.copy(categoryId = food.id, note = "Wocheneinkauf"), service.transactions().single())
    }

    @Test
    fun editsOfBankFactsOfAnImportedTransactionAreRejected() = kontorTest {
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
        for ((_, request) in edits) {
            val error = assertKontorError(KontorErrorKind.LOCKED, IMPORTED_FIELD_LOCKED) {
                service.updateTransaction(imported.id, request)
            }
            assertEquals(true, error.message.isNotBlank())
        }
        assertEquals(listOf(imported), service.transactions())
    }

    @Test
    fun aRejectedEditOfAnImportedTransactionDoesNotApplyItsCategoryOrNote() = kontorTest {
        rule()
        val imported = importEmail("netto-single").single()
        assertKontorError(KontorErrorKind.LOCKED, IMPORTED_FIELD_LOCKED) {
            service.updateTransaction(imported.id, UpdateTransactionRequest(categoryId = category("Abos").id, note = "x", merchant = "Anders"))
        }
        assertEquals(listOf(imported), service.transactions())
    }

    @Test
    fun resendingTheUnchangedBankFactsOfAnImportedTransactionIsFine() = kontorTest {
        rule()
        val imported = importEmail("netto-single").single()
        val food = category("Lebensmittel")
        service.updateTransaction(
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
        assertEquals(imported.copy(categoryId = food.id), service.transactions().single())
    }

    @Test
    fun aManualTransactionCanBeDeletedPermanently() = kontorTest {
        val keep = manual(merchant = "Bleibt")
        val drop = manual(merchant = "Weg")

        service.deleteTransaction(drop.id)

        assertEquals(listOf(keep), service.transactions())
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.deleteTransaction(drop.id) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.updateTransaction(drop.id, UpdateTransactionRequest(note = "x")) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.deleteTransaction(9999) }
    }

    @Test
    fun aDeletedImportedTransactionNeverReappearsOnLaterPulls() = kontorTest {
        rule()
        val imported = importEmail("netto-single").single()

        service.deleteTransaction(imported.id)
        assertEquals(emptyList(), service.transactions())

        repeat(3) {
            assertEquals(PullResult(), service.pull())
            assertEquals(emptyList(), service.transactions())
        }
        rule("kontowecker@sparkasse.de", SelectorType.SENDER)
        assertEquals(PullResult(), service.pull())
        assertEquals(emptyList(), service.transactions())
        assertEquals(0, service.reviewCount())
        assertEquals(true, "Kontor/Imported" in mailbox.labelsOf("<netto-single-0001@kontowecker.sparkasse.de>"))
    }

    @Test
    fun deletingOneLineOfAMultiLineEmailKeepsTheOthersAndTheDeletedOneStaysGoneAfterNewEmails() = kontorTest {
        rule()
        val lines = importEmail("multi-line")
        assertEquals(3, lines.size)
        val dropped = lines.first { it.merchant == "Bäckerei Muster" }

        service.deleteTransaction(dropped.id)
        importEmail("saldo-4", Instant.parse("2026-03-14T09:00:00Z"))
        service.pull()

        val merchants = service.transactions().map { it.merchant }
        assertEquals(false, "Bäckerei Muster" in merchants)
        assertEquals(setOf("Markt Beispiel", "Erstattung Versand GmbH", "Muster Arbeitgeber GmbH"), merchants.toSet())
    }

    @Test
    fun deletingAnImportRuleKeepsItsTransactions() = kontorTest {
        val rule = rule()
        val imported = importEmail("multi-line")
        val manual = manual()

        service.deleteImportRule(rule.id)

        assertEquals((imported + manual).map { it.id }.sorted(), service.transactions().map { it.id }.sorted())
        service.pull()
        assertEquals(imported.size + 1, service.transactions().size)
    }

    private suspend fun TestKontor.openGap(): Gap {
        rule()
        mailbox.add("saldo-1", Instant.parse("2026-03-10T09:00:00Z"), labels = setOf(label))
        mailbox.add("saldo-3", Instant.parse("2026-03-12T09:00:00Z"), labels = setOf(label))
        service.pull()
        return service.gaps().single().also { assertEquals(GapState.OPEN, it.state) }
    }

    @Test
    fun deletingTheManualTransactionThatFilledAGapReopensTheGap() = kontorTest {
        val gap = openGap()
        val filler = manual(account = "Giro", cents = 1000, merchant = "Nachtrag", date = LocalDate(2026, 3, 11))
        assertEquals(GapState.FILLED, service.gaps().single().state)

        service.deleteTransaction(filler.id)

        val reopened = service.gaps().single()
        assertEquals(gap.id, reopened.id)
        assertEquals(GapState.OPEN, reopened.state)
        assertNull(reopened.resolvedAt)
        assertEquals(listOf(reopened), service.overview().openGaps)
    }

    @Test
    fun editingAFillingTransactionToAnotherAmountReopensTheGapUntilItMatchesAgain() = kontorTest {
        openGap()
        val filler = manual(account = "Giro", cents = 1000, merchant = "Nachtrag")
        assertEquals(GapState.FILLED, service.gaps().single().state)

        service.updateTransaction(filler.id, UpdateTransactionRequest(amountCents = 900))
        assertEquals(GapState.OPEN, service.gaps().single().state)

        service.updateTransaction(filler.id, UpdateTransactionRequest(amountCents = 1000))
        assertEquals(GapState.FILLED, service.gaps().single().state)
    }

    @Test
    fun editingOnlyTheNoteOrDateOfAFillingTransactionKeepsTheGapFilled() = kontorTest {
        openGap()
        val filler = manual(account = "Giro", cents = 1000, merchant = "Nachtrag")
        service.updateTransaction(filler.id, UpdateTransactionRequest(note = "Bar bezahlt", date = LocalDate(2026, 3, 11)))
        assertEquals(GapState.FILLED, service.gaps().single().state)
    }

    @Test
    fun movingAFillingTransactionToAnotherAccountReopensTheGap() = kontorTest {
        openGap()
        val filler = manual(account = "Giro", cents = 1000, merchant = "Nachtrag")
        service.updateTransaction(filler.id, UpdateTransactionRequest(accountId = account("Bargeld").id))
        assertEquals(GapState.OPEN, service.gaps().single().state)
    }

    @Test
    fun editingAManualTransactionToTheMissingAmountFillsAnOpenGap() = kontorTest {
        openGap()
        val tx = manual(account = "Giro", cents = 777, merchant = "Nachtrag")
        assertEquals(GapState.OPEN, service.gaps().single().state)

        service.updateTransaction(tx.id, UpdateTransactionRequest(amountCents = 1000))

        assertEquals(GapState.FILLED, service.gaps().single().state)
    }

    @Test
    fun anAcknowledgedGapStaysAcknowledgedWhenManualTransactionsChange() = kontorTest {
        val gap = openGap()
        service.acknowledgeGap(gap.id)
        val tx = manual(account = "Giro", cents = 1000, merchant = "Nachtrag")
        service.deleteTransaction(tx.id)
        assertEquals(GapState.ACKNOWLEDGED, service.gaps().single().state)
    }
}
