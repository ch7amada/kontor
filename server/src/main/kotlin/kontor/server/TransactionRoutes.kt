package kontor.server

import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.http.HttpStatusCode
import kontor.shared.TransactionDto
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Clock

private val monthPattern = Regex("""\d{4}-(0[1-9]|1[0-2])""")

/**
 * Transactions: `GET /api/transactions[?month=YYYY-MM&categoryId=&accountId=&q=]` (filters AND-combine; `q` is a
 * case-insensitive substring of Merchant or note), see also create in the application module.
 */
internal fun Route.transactionRoutes(db: Database, clock: Clock) {
    get("/transactions") {
        val params = call.request.queryParameters
        val month = params["month"]?.takeIf { it.isNotBlank() }
        if (month != null && !monthPattern.matches(month)) return@get call.respondError(HttpStatusCode.BadRequest, "Ungültiger Monat (erwartet: JJJJ-MM)")
        val categoryId = params["categoryId"]?.let { it.toLongOrNull() ?: return@get call.respondError(HttpStatusCode.BadRequest, "Ungültige Kategorie") }
        val accountId = params["accountId"]?.let { it.toLongOrNull() ?: return@get call.respondError(HttpStatusCode.BadRequest, "Ungültiges Konto") }
        val query = params["q"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val listed: List<TransactionDto> = transaction(db) {
            Transactions.selectAll().where {
                var all = Op.TRUE as Op<Boolean>
                if (month != null) all = all and (Transactions.date like "$month-%")
                if (categoryId != null) all = all and (Transactions.categoryId eq categoryId)
                if (accountId != null) all = all and (Transactions.accountId eq accountId)
                all
            }
                .orderBy(Transactions.date to SortOrder.DESC, Transactions.id to SortOrder.DESC)
                .filter { query == null || it[Transactions.merchant].lowercase().contains(query) || it[Transactions.note]?.lowercase()?.contains(query) == true }
                .map { it.toDto() }
        }
        call.respond(listed)
    }
}
