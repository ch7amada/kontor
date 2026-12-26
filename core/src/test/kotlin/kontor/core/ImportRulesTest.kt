package kontor.core

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class ImportRulesTest {
    private fun TestKontor.giro(): Account = service.accounts().single { it.name == "Giro" }

    private fun request(accountId: Long, type: SelectorType = SelectorType.LABEL, selector: String = "Sparkasse") =
        ImportRuleRequest(type, selector, accountId, LocalDate(2026, 3, 1))

    @Test
    fun noRulesAtFirst() = kontorTest {
        assertEquals(emptyList(), service.importRules())
    }

    @Test
    fun ruleByLabelAndRuleBySenderCanBeCreatedAndListed() = kontorTest {
        val giro = giro()
        val byLabel = service.createImportRule(request(giro.id))
        val bySender = service.createImportRule(request(giro.id, SelectorType.SENDER, "kontowecker@sparkasse.de"))

        assertEquals(ImportRule(byLabel.id, SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)), byLabel)
        assertEquals(SelectorType.SENDER, bySender.selectorType)
        assertEquals(listOf(byLabel, bySender), service.importRules())
    }

    @Test
    fun ruleCanBeEdited() = kontorTest {
        val giro = giro()
        val rule = service.createImportRule(request(giro.id))

        val updated = service.updateImportRule(rule.id, ImportRuleRequest(SelectorType.SENDER, "  alerts@sparkasse.de ", giro.id, LocalDate(2026, 1, 15)))

        val expected = ImportRule(rule.id, SelectorType.SENDER, "alerts@sparkasse.de", giro.id, LocalDate(2026, 1, 15))
        assertEquals(expected, updated)
        assertEquals(listOf(expected), service.importRules())
    }

    @Test
    fun ruleCanBeDeleted() = kontorTest {
        val giro = giro()
        val keep = service.createImportRule(request(giro.id, selector = "A"))
        val drop = service.createImportRule(request(giro.id, selector = "B"))

        service.deleteImportRule(drop.id)

        assertEquals(listOf(keep), service.importRules())
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.deleteImportRule(drop.id) }
    }

    @Test
    fun invalidRulesAreRejected() = kontorTest {
        val giro = giro()
        val rule = service.createImportRule(request(giro.id))

        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.createImportRule(request(giro.id, selector = "   ")) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.createImportRule(request(accountId = 9999)) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.updateImportRule(rule.id, request(accountId = 9999)) }
        assertKontorError(KontorErrorKind.BAD_REQUEST) { service.updateImportRule(rule.id, request(giro.id, selector = "")) }
        assertKontorError(KontorErrorKind.NOT_FOUND) { service.updateImportRule(9999, request(giro.id)) }
        assertEquals(listOf(rule), service.importRules())
    }
}
