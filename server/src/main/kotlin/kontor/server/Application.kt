package kontor.server

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kontor.shared.AccountDto
import kontor.shared.ApiError
import kontor.shared.BackupStatusDto
import kontor.shared.MailboxStatusDto
import kontor.shared.StatusDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.Origin
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * @param mailbox the Mailbox to Pull from; null while none is configured (Pulls then answer 503).
 * @param pullSchedule when to Pull by itself; null for no scheduled Pulls (on demand only).
 * @param suggester the Category Suggester; null while none is configured (nothing is suggested, Transactions stay uncategorized).
 */
fun Application.kontorModule(
    db: Database,
    clock: Clock = Clock.System,
    backup: BackupConfig? = null,
    mailbox: Mailbox? = null,
    pullSchedule: PullSchedule? = null,
    suggester: CategorySuggester? = null,
    suggestionSchedule: SuggestionSchedule = SuggestionSchedule(),
) {
    val backupJob = backup?.let { BackupJob(it, clock).also { job -> job.start(this) } }
    install(ContentNegotiation) { json() }
    val pulls = mailbox?.let { PullService(db, it, clock) }
    if (pulls != null && pullSchedule != null) pulls.startSchedule(this, pullSchedule)
    val suggestions = SuggestionService(db, suggester, clock, suggestionSchedule).also { it.start(this) }
    install(StatusPages) {
        exception<BadRequestException> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, ApiError("Ungültige Anfrage"))
        }
    }
    routing {
        route("/api") {
            get("/status") {
                val suggestionStatus = suggestions.status()
                call.respond(
                    StatusDto(
                        backup = backupJob?.status ?: BackupStatusDto(),
                        mailbox = pulls?.status() ?: MailboxStatusDto(reviewCount = reviewCount(db)),
                        mailboxConnection = pulls?.connection(),
                        suggestionsPending = suggestionStatus.pending,
                        suggestionsUnconfirmed = suggestionStatus.unconfirmed,
                        suggestionsError = suggestionStatus.error,
                        suggestionsRetryAt = suggestionStatus.retryAt,
                    ),
                )
            }
            importRuleRoutes(db)
            reviewRoutes(db, clock)
            categoryRoutes(db)
            suggestionRoutes(db)
            gapRoutes(db, clock)
            post("/pull") {
                if (pulls == null) return@post call.respondError(HttpStatusCode.ServiceUnavailable, "Kein Postfach konfiguriert")
                call.respond(pulls.pull())
            }
            get("/accounts") {
                call.respond(transaction(db) { Accounts.selectAll().orderBy(Accounts.id).map { AccountDto(it[Accounts.id], it[Accounts.name]) } })
            }
            get("/transactions") {
                call.respond(
                    transaction(db) {
                        Transactions.selectAll()
                            .orderBy(Transactions.date to SortOrder.DESC, Transactions.id to SortOrder.DESC)
                            .map { it.toDto() }
                    },
                )
            }
            put("/transactions/{id}") {
                val id = call.parameters["id"]?.toLongOrNull() ?: return@put call.respondError(HttpStatusCode.NotFound, "Umsatz nicht gefunden")
                val request = call.receive<UpdateTransactionRequest>()
                val outcome = transaction(db) {
                    val current = Transactions.selectAll().where { Transactions.id eq id }.singleOrNull()
                        ?: return@transaction HttpStatusCode.NotFound to "Umsatz nicht gefunden"
                    if (request.categoryId != null && !categoryExists(request.categoryId!!)) {
                        return@transaction HttpStatusCode.NotFound to "Kategorie nicht gefunden"
                    }
                    Transactions.update({ Transactions.id eq id }) {
                        it[categoryId] = request.categoryId
                        it[note] = request.note?.trim()?.takeIf { n -> n.isNotEmpty() }
                    }
                    // Only a changed Category (or confirming a Vorschlag) teaches the Merchant Category; a note-only save must not undo a later choice.
                    recordOwnerCategory(current, request.categoryId)
                    HttpStatusCode.OK to Transactions.selectAll().where { Transactions.id eq id }.single().toDto()
                }
                val (status, body) = outcome
                if (status == HttpStatusCode.OK) call.respond(body as TransactionDto) else call.respondError(status, body as String)
            }
            post("/transactions") {
                val request = call.receive<CreateTransactionRequest>()
                if (request.amountCents <= 0) return@post call.respondError(HttpStatusCode.BadRequest, "Der Betrag muss größer als 0 sein")
                if (request.merchant.isBlank()) return@post call.respondError(HttpStatusCode.BadRequest, "Händler fehlt")
                val created = transaction(db) {
                    if (Accounts.selectAll().where { Accounts.id eq request.accountId }.empty()) return@transaction null
                    val signed = if (request.direction == Direction.OUT) -request.amountCents else request.amountCents
                    val id = Transactions.insert {
                        it[accountId] = request.accountId
                        it[date] = request.date.toString()
                        it[amountCents] = signed
                        it[merchant] = request.merchant.trim()
                        it[note] = request.note?.takeIf { n -> n.isNotBlank() }
                        it[origin] = Origin.MANUAL.name
                        it[createdAt] = clock.now().toString()
                    }[Transactions.id]
                    fillGapFor(request.accountId, signed, id, clock.now())
                    Transactions.selectAll().where { Transactions.id eq id }.single().toDto()
                }
                if (created == null) call.respondError(HttpStatusCode.NotFound, "Konto nicht gefunden")
                else call.respond(HttpStatusCode.Created, created)
            }
        }
        // The wasm web app; only on the classpath when the server is built with -PbundleWeb.
        staticResources("/", "web")
    }
}

internal suspend fun io.ktor.server.application.ApplicationCall.respondError(status: HttpStatusCode, message: String) =
    respond(status, ApiError(message))

internal fun ResultRow.toDto(): TransactionDto {
    val cents = this[Transactions.amountCents]
    return TransactionDto(
        id = this[Transactions.id],
        accountId = this[Transactions.accountId],
        date = LocalDate.parse(this[Transactions.date]),
        amountCents = cents,
        direction = if (cents < 0) Direction.OUT else Direction.IN,
        merchant = this[Transactions.merchant],
        note = this[Transactions.note],
        origin = Origin.valueOf(this[Transactions.origin]),
        createdAt = Instant.parse(this[Transactions.createdAt]),
        categoryId = this[Transactions.categoryId],
        emailId = this[Transactions.emailId],
        suggested = this[Transactions.suggestion] == SUGGESTION_APPLIED,
    )
}
