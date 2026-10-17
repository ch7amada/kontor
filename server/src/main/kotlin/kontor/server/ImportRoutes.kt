package kontor.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kontor.shared.ImportRuleDto
import kontor.shared.ImportRuleRequest
import kontor.shared.SelectorType
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

/** Import Rule CRUD. Deleting a rule keeps every Transaction it imported. */
fun Route.importRuleRoutes(db: Database) {
    get("/import-rules") {
        call.respond(transaction(db) { ImportRules.selectAll().orderBy(ImportRules.id).map { it.toRuleDto() } })
    }
    post("/import-rules") {
        val request = call.receive<ImportRuleRequest>()
        val selector = request.selector.trim()
        if (selector.isEmpty()) return@post call.respondError(HttpStatusCode.BadRequest, "Bitte ein Label oder einen Absender angeben")
        val created = transaction(db) {
            if (!accountExists(request.accountId)) return@transaction null
            val id = ImportRules.insert {
                it[selectorType] = request.selectorType.name
                it[ImportRules.selector] = selector
                it[accountId] = request.accountId
                it[startDate] = request.startDate.toString()
            }[ImportRules.id]
            ImportRules.selectAll().where { ImportRules.id eq id }.single().toRuleDto()
        }
        if (created == null) call.respondError(HttpStatusCode.NotFound, "Konto nicht gefunden")
        else call.respond(HttpStatusCode.Created, created)
    }
    put("/import-rules/{id}") {
        val id = call.parameters["id"]?.toLongOrNull() ?: return@put call.respondError(HttpStatusCode.NotFound, "Importregel nicht gefunden")
        val request = call.receive<ImportRuleRequest>()
        val selector = request.selector.trim()
        if (selector.isEmpty()) return@put call.respondError(HttpStatusCode.BadRequest, "Bitte ein Label oder einen Absender angeben")
        val updated = transaction(db) {
            if (ImportRules.selectAll().where { ImportRules.id eq id }.empty()) return@transaction ImportRuleOutcome.RuleMissing
            if (!accountExists(request.accountId)) return@transaction ImportRuleOutcome.AccountMissing
            ImportRules.update({ ImportRules.id eq id }) {
                it[selectorType] = request.selectorType.name
                it[ImportRules.selector] = selector
                it[accountId] = request.accountId
                it[startDate] = request.startDate.toString()
            }
            ImportRuleOutcome.Done(ImportRules.selectAll().where { ImportRules.id eq id }.single().toRuleDto())
        }
        when (updated) {
            ImportRuleOutcome.RuleMissing -> call.respondError(HttpStatusCode.NotFound, "Importregel nicht gefunden")
            ImportRuleOutcome.AccountMissing -> call.respondError(HttpStatusCode.NotFound, "Konto nicht gefunden")
            is ImportRuleOutcome.Done -> call.respond(updated.rule)
        }
    }
    delete("/import-rules/{id}") {
        val id = call.parameters["id"]?.toLongOrNull() ?: return@delete call.respondError(HttpStatusCode.NotFound, "Importregel nicht gefunden")
        val removed = transaction(db) { ImportRules.deleteWhere { ImportRules.id eq id } }
        if (removed == 0) call.respondError(HttpStatusCode.NotFound, "Importregel nicht gefunden")
        else call.respond(HttpStatusCode.NoContent)
    }
}

private sealed interface ImportRuleOutcome {
    data object RuleMissing : ImportRuleOutcome
    data object AccountMissing : ImportRuleOutcome
    data class Done(val rule: ImportRuleDto) : ImportRuleOutcome
}

private fun accountExists(id: Long) = !Accounts.selectAll().where { Accounts.id eq id }.empty()

internal fun ResultRow.toRuleDto() = ImportRuleDto(
    id = this[ImportRules.id],
    selectorType = SelectorType.valueOf(this[ImportRules.selectorType]),
    selector = this[ImportRules.selector],
    accountId = this[ImportRules.accountId],
    startDate = LocalDate.parse(this[ImportRules.startDate]),
)
