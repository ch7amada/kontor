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
import kontor.shared.ImportRuleDto
import kontor.shared.ImportRuleRequest
import kontor.shared.SelectorType
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class ImportRulesApiTest {
    private suspend fun TestKontor.giro(): AccountDto = client.get("/api/accounts").body<List<AccountDto>>().single { it.name == "Giro" }
    private suspend fun TestKontor.rules(): List<ImportRuleDto> = client.get("/api/import-rules").body()

    private suspend fun TestKontor.create(r: ImportRuleRequest): HttpResponse = client.post("/api/import-rules") {
        contentType(ContentType.Application.Json)
        setBody(r)
    }

    private suspend fun TestKontor.update(id: Long, r: ImportRuleRequest): HttpResponse = client.put("/api/import-rules/$id") {
        contentType(ContentType.Application.Json)
        setBody(r)
    }

    private fun request(accountId: Long, type: SelectorType = SelectorType.LABEL, selector: String = "Sparkasse") =
        ImportRuleRequest(type, selector, accountId, LocalDate(2026, 3, 1))

    @Test
    fun noRulesAtFirst() = kontorTest {
        assertEquals(emptyList(), rules())
    }

    @Test
    fun ruleByLabelAndRuleBySenderCanBeCreatedAndListed() = kontorTest {
        val giro = giro()
        val byLabel = create(request(giro.id)).also { assertEquals(HttpStatusCode.Created, it.status) }.body<ImportRuleDto>()
        val bySender = create(request(giro.id, SelectorType.SENDER, "kontowecker@sparkasse.de"))
            .also { assertEquals(HttpStatusCode.Created, it.status) }.body<ImportRuleDto>()

        assertEquals(ImportRuleDto(byLabel.id, SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)), byLabel)
        assertEquals(SelectorType.SENDER, bySender.selectorType)
        assertEquals(listOf(byLabel, bySender), rules())
    }

    @Test
    fun ruleCanBeEdited() = kontorTest {
        val giro = giro()
        val rule = create(request(giro.id)).body<ImportRuleDto>()

        val response = update(rule.id, ImportRuleRequest(SelectorType.SENDER, "  alerts@sparkasse.de ", giro.id, LocalDate(2026, 1, 15)))

        assertEquals(HttpStatusCode.OK, response.status)
        val expected = ImportRuleDto(rule.id, SelectorType.SENDER, "alerts@sparkasse.de", giro.id, LocalDate(2026, 1, 15))
        assertEquals(expected, response.body<ImportRuleDto>())
        assertEquals(listOf(expected), rules())
    }

    @Test
    fun ruleCanBeDeleted() = kontorTest {
        val giro = giro()
        val keep = create(request(giro.id, selector = "A")).body<ImportRuleDto>()
        val drop = create(request(giro.id, selector = "B")).body<ImportRuleDto>()

        assertEquals(HttpStatusCode.NoContent, client.delete("/api/import-rules/${drop.id}").status)

        assertEquals(listOf(keep), rules())
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/import-rules/${drop.id}").status)
    }

    @Test
    fun invalidRulesAreRejected() = kontorTest {
        val giro = giro()
        val rule = create(request(giro.id)).body<ImportRuleDto>()

        assertEquals(HttpStatusCode.BadRequest, create(request(giro.id, selector = "   ")).status)
        assertEquals(HttpStatusCode.NotFound, create(request(accountId = 9999)).status)
        assertEquals(HttpStatusCode.NotFound, update(rule.id, request(accountId = 9999)).status)
        assertEquals(HttpStatusCode.BadRequest, update(rule.id, request(giro.id, selector = "")).status)
        assertEquals(HttpStatusCode.NotFound, update(9999, request(giro.id)).status)
        assertEquals(listOf(rule), rules())
    }
}
