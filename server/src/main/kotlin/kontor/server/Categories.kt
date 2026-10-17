package kontor.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kontor.shared.CategoryDto
import kontor.shared.CategoryRequest
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lowerCase
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert

/**
 * The Category a new Transaction of [merchant] starts with: its Merchant Category, or null (uncategorized).
 * The one place that decides this. A Merchant without one starts uncategorized and is queued for a Category Suggestion (see `Suggestions.kt`).
 */
internal fun JdbcTransaction.categoryForMerchant(merchant: String): Long? =
    MerchantCategories.selectAll().where { MerchantCategories.merchant eq merchant }
        .singleOrNull()?.get(MerchantCategories.categoryId)

/** Makes [categoryId] the Merchant Category of [merchant] (exact string), replacing any earlier one. */
internal fun JdbcTransaction.rememberMerchantCategory(merchant: String, categoryId: Long) {
    MerchantCategories.upsert { it[MerchantCategories.merchant] = merchant; it[MerchantCategories.categoryId] = categoryId }
}

internal fun JdbcTransaction.categoryExists(id: Long) = !Categories.selectAll().where { Categories.id eq id }.empty()

private fun JdbcTransaction.nameTaken(name: String, exceptId: Long?) =
    !Categories.selectAll().where {
        val sameName = Categories.name.lowerCase() eq name.lowercase()
        if (exceptId == null) sameName else sameName and (Categories.id neq exceptId)
    }.empty()

/** Category CRUD. Deleting one leaves its Transactions uncategorized and drops the Merchant Category entries pointing at it. */
fun Route.categoryRoutes(db: Database) {
    get("/categories") {
        call.respond(transaction(db) { Categories.selectAll().orderBy(Categories.id).map { it.toCategoryDto() } })
    }
    post("/categories") {
        val name = call.receive<CategoryRequest>().name.trim()
        if (name.isEmpty()) return@post call.respondError(HttpStatusCode.BadRequest, "Name der Kategorie fehlt")
        val created = transaction(db) {
            if (nameTaken(name, null)) return@transaction null
            val id = Categories.insert { it[Categories.name] = name }[Categories.id]
            CategoryDto(id, name)
        }
        if (created == null) call.respondError(HttpStatusCode.Conflict, "Diese Kategorie gibt es schon")
        else call.respond(HttpStatusCode.Created, created)
    }
    put("/categories/{id}") {
        val id = call.parameters["id"]?.toLongOrNull() ?: return@put call.respondError(HttpStatusCode.NotFound, "Kategorie nicht gefunden")
        val name = call.receive<CategoryRequest>().name.trim()
        if (name.isEmpty()) return@put call.respondError(HttpStatusCode.BadRequest, "Name der Kategorie fehlt")
        val outcome = transaction(db) {
            when {
                !categoryExists(id) -> HttpStatusCode.NotFound
                nameTaken(name, exceptId = id) -> HttpStatusCode.Conflict
                else -> {
                    Categories.update({ Categories.id eq id }) { it[Categories.name] = name }
                    HttpStatusCode.OK
                }
            }
        }
        when (outcome) {
            HttpStatusCode.NotFound -> call.respondError(outcome, "Kategorie nicht gefunden")
            HttpStatusCode.Conflict -> call.respondError(outcome, "Diese Kategorie gibt es schon")
            else -> call.respond(CategoryDto(id, name))
        }
    }
    delete("/categories/{id}") {
        val id = call.parameters["id"]?.toLongOrNull() ?: return@delete call.respondError(HttpStatusCode.NotFound, "Kategorie nicht gefunden")
        val removed = transaction(db) {
            // A deleted Category also takes the Vorschläge for it with it: those Transactions are simply uncategorized.
            Transactions.update({ Transactions.categoryId eq id }) { it[categoryId] = null; it[suggestion] = null }
            MerchantCategories.deleteWhere { MerchantCategories.categoryId eq id }
            Categories.deleteWhere { Categories.id eq id }
        }
        if (removed == 0) call.respondError(HttpStatusCode.NotFound, "Kategorie nicht gefunden")
        else call.respond(HttpStatusCode.NoContent)
    }
}

private fun ResultRow.toCategoryDto() = CategoryDto(this[Categories.id], this[Categories.name])
