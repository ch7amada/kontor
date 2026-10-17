package kontor.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kontor.shared.Direction
import kontor.shared.Origin
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kontor.shared.originalAmountProblem
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.math.abs
import kotlin.time.Clock

/** Error code of the 422 answer to an edit of amount, date, Merchant or Konto of an imported Transaction. */
const val IMPORTED_FIELD_LOCKED = "imported_field_locked"

private sealed interface EditOutcome {
    data class Done(val transaction: TransactionDto) : EditOutcome
    data class Failed(val status: HttpStatusCode, val message: String, val code: String? = null) : EditOutcome
}

private val monthPattern = Regex("""\d{4}-(0[1-9]|1[0-2])""")

/**
 * Transactions: `GET /api/transactions[?month=YYYY-MM&categoryId=&accountId=&q=]` (filters AND-combine; `q` is a
 * case-insensitive substring of Merchant or note), `PUT /api/transactions/{id}` and `DELETE /api/transactions/{id}`.
 * Creating a manual Transaction is in the application module.
 *
 * Imported = origin EMAIL, i.e. created by Extraction. A manual Transaction (origin MANUAL), including one the owner
 * created from an email in Review, is fully editable.
 *
 * Gaps: a manual Transaction fills a Gap by account and exact signed amount (see [fillGapFor]). Editing its account
 * or amount, or deleting it, reopens the Gap it filled (the money is missing again); an edit that makes it match an
 * open Gap fills that one. A note, date or Category change leaves Gaps alone.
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
    put("/transactions/{id}") {
        val id = call.parameters["id"]?.toLongOrNull() ?: return@put call.respondError(HttpStatusCode.NotFound, "Umsatz nicht gefunden")
        val request = call.receive<UpdateTransactionRequest>()
        if (request.categoryId != null && request.clearCategory) return@put call.respondError(HttpStatusCode.BadRequest, "Kategorie setzen und entfernen widerspricht sich")
        if (request.amountCents != null && request.amountCents!! <= 0) return@put call.respondError(HttpStatusCode.BadRequest, "Der Betrag muss größer als 0 sein")
        if (request.merchant != null && request.merchant!!.isBlank()) return@put call.respondError(HttpStatusCode.BadRequest, "Händler fehlt")
        if (request.originalAmount != null && request.clearOriginalAmount) {
            return@put call.respondError(HttpStatusCode.BadRequest, "Originalbetrag setzen und entfernen widerspricht sich")
        }
        request.originalAmount?.let(::originalAmountProblem)?.let { return@put call.respondError(HttpStatusCode.BadRequest, it) }
        val outcome = transaction(db) { edit(id, request, clock) }
        when (outcome) {
            is EditOutcome.Done -> call.respond(outcome.transaction)
            is EditOutcome.Failed -> call.respondError(outcome.status, outcome.message, outcome.code)
        }
    }
    delete("/transactions/{id}") {
        val id = call.parameters["id"]?.toLongOrNull() ?: return@delete call.respondError(HttpStatusCode.NotFound, "Umsatz nicht gefunden")
        // Only the Transaction goes. Its email stays processed (ADR-0003), so no Pull brings an imported one back.
        val removed = transaction(db) {
            reopenGapsFilledBy(id)
            Transactions.deleteWhere { Transactions.id eq id }
        }
        if (removed == 0) call.respondError(HttpStatusCode.NotFound, "Umsatz nicht gefunden")
        else call.respond(HttpStatusCode.NoContent)
    }
}

private fun org.jetbrains.exposed.v1.jdbc.JdbcTransaction.edit(id: Long, r: UpdateTransactionRequest, clock: Clock): EditOutcome {
    val current = Transactions.selectAll().where { Transactions.id eq id }.singleOrNull()
        ?: return EditOutcome.Failed(HttpStatusCode.NotFound, "Umsatz nicht gefunden")
    if (r.categoryId != null && !categoryExists(r.categoryId!!)) return EditOutcome.Failed(HttpStatusCode.NotFound, "Kategorie nicht gefunden")

    val currentCents = current[Transactions.amountCents]
    val currentDirection = if (currentCents < 0) Direction.OUT else Direction.IN
    val imported = Origin.valueOf(current[Transactions.origin]) == Origin.EMAIL
    val merchant = r.merchant?.trim()
    if (imported) {
        val locked = buildList {
            if (r.accountId != null && r.accountId != current[Transactions.accountId]) add("Konto")
            if (r.date != null && r.date.toString() != current[Transactions.date]) add("Datum")
            if (r.amountCents != null && r.amountCents != abs(currentCents)) add("Betrag")
            if (r.direction != null && r.direction != currentDirection) add("Richtung")
            if (merchant != null && merchant != current[Transactions.merchant]) add("Händler")
            val original = current.originalAmount()
            if ((r.originalAmount != null && r.originalAmount != original) || (r.clearOriginalAmount && original != null)) add("Originalbetrag")
        }
        if (locked.isNotEmpty()) {
            return EditOutcome.Failed(
                HttpStatusCode.UnprocessableEntity,
                "${locked.joinToString(", ")} eines importierten Umsatzes lässt sich nicht ändern. Nur Kategorie und Notiz sind änderbar.",
                IMPORTED_FIELD_LOCKED,
            )
        }
    } else if (r.accountId != null && Accounts.selectAll().where { Accounts.id eq r.accountId!! }.empty()) {
        return EditOutcome.Failed(HttpStatusCode.NotFound, "Konto nicht gefunden")
    }

    val newCategory = when {
        r.clearCategory -> null
        r.categoryId != null -> r.categoryId
        else -> current[Transactions.categoryId]
    }
    val newNote = if (r.note != null) r.note!!.trim().takeIf { it.isNotEmpty() } else current[Transactions.note]
    val newAccount = if (imported) current[Transactions.accountId] else r.accountId ?: current[Transactions.accountId]
    val newDate = if (imported) current[Transactions.date] else r.date?.toString() ?: current[Transactions.date]
    val newMerchant = if (imported) current[Transactions.merchant] else merchant ?: current[Transactions.merchant]
    val newOriginal = when {
        imported -> current.originalAmount()
        r.clearOriginalAmount -> null
        else -> r.originalAmount ?: current.originalAmount()
    }
    val newCents = if (imported) {
        currentCents
    } else {
        val magnitude = r.amountCents ?: abs(currentCents)
        if ((r.direction ?: currentDirection) == Direction.OUT) -magnitude else magnitude
    }

    Transactions.update({ Transactions.id eq id }) {
        it[categoryId] = newCategory
        it[note] = newNote
        it[accountId] = newAccount
        it[date] = newDate
        it[amountCents] = newCents
        it[Transactions.merchant] = newMerchant
        it.setOriginalAmount(newOriginal)
    }
    // Only an explicit Category choice (set, same one = confirming a Vorschlag, or cleared) is the owner's decision: a changed one
    // (or a confirmed Vorschlag) teaches the Merchant Category under the Merchant as saved and settles the suggestion flow; a note-only
    // or Merchant-only save must not touch it.
    if (r.categoryId != null || r.clearCategory) recordOwnerCategory(current, newCategory, newMerchant)
    if (!imported && (newAccount != current[Transactions.accountId] || newCents != currentCents)) {
        reopenGapsFilledBy(id)
        fillGapFor(newAccount, newCents, id, clock.now())
    }
    return EditOutcome.Done(Transactions.selectAll().where { Transactions.id eq id }.single().toDto())
}
