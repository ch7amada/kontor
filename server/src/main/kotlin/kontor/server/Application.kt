package kontor.server

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.http.content.CompressedFileType
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kontor.shared.AccountDto
import kontor.shared.AccountKind
import kontor.shared.ApiError
import kontor.shared.BackupStatusDto
import kontor.shared.MailboxStatusDto
import kontor.shared.StatusDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.Origin
import kontor.shared.OriginalAmountDto
import kontor.shared.originalAmountProblem
import kontor.shared.TransactionDto
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * @param mailbox the Mailbox to Pull from; null while none is configured (Pulls then answer 503).
 * @param pullSchedule when to Pull by itself; null for no scheduled Pulls (on demand only).
 * @param suggester the Category Suggester; null while none is configured (nothing is suggested, Transactions stay uncategorized).
 * @param bankDomain the domain (or parent domain) a Transaction Email must carry a DKIM pass for.
 */
fun Application.kontorModule(
    db: Database,
    clock: Clock = Clock.System,
    backup: BackupConfig? = null,
    mailbox: Mailbox? = null,
    pullSchedule: PullSchedule? = null,
    suggester: CategorySuggester? = null,
    suggestionSchedule: SuggestionSchedule = SuggestionSchedule(),
    bankDomain: String = DEFAULT_BANK_DOMAIN,
) {
    val backupJob = backup?.let { BackupJob(it, clock).also { job -> job.start(this) } }
    install(ContentNegotiation) { json() }
    val pulls = mailbox?.let { PullService(db, it, clock, bankDomain, queueSuggestions = suggester != null) }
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
            merchantCategoryRoutes(db)
            suggestionRoutes(db)
            gapRoutes(db, clock)
            post("/pull") {
                if (pulls == null) return@post call.respondError(HttpStatusCode.ServiceUnavailable, "Kein Postfach konfiguriert")
                call.respond(pulls.pull())
            }
            get("/accounts") {
                call.respond(transaction(db) { Accounts.selectAll().orderBy(Accounts.id).map { it.toAccountDto() } })
            }
            transactionRoutes(db, clock)
            post("/transactions") {
                val request = call.receive<CreateTransactionRequest>()
                if (request.amountCents <= 0) return@post call.respondError(HttpStatusCode.BadRequest, "Der Betrag muss größer als 0 sein")
                if (request.merchant.isBlank()) return@post call.respondError(HttpStatusCode.BadRequest, "Händler fehlt")
                request.originalAmount?.let(::originalAmountProblem)?.let { return@post call.respondError(HttpStatusCode.BadRequest, it) }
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
                        it.setOriginalAmount(request.originalAmount)
                    }[Transactions.id]
                    fillGapFor(request.accountId, signed, id, clock.now())
                    Transactions.selectAll().where { Transactions.id eq id }.single().toDto()
                }
                if (created == null) call.respondError(HttpStatusCode.NotFound, "Konto nicht gefunden")
                else call.respond(HttpStatusCode.Created, created)
            }
        }
        // The wasm web app; only on the classpath when the server is built with -PbundleWeb, which also writes the .gz
        // copies served to browsers that accept gzip.
        staticResources("/", "web") {
            preCompressed(CompressedFileType.GZIP)
            modify { url, call -> call.response.header(HttpHeaders.CacheControl, webCacheControl(url.path)) }
        }
    }
}

/** Webpack's emitted assets are named by a hash of their content (`<20 hex digits>.wasm`), served as is or as its `.gz`. */
private val HASHED_WEB_ASSET = Regex("[0-9a-f]{20}\\.wasm(\\.gz)?")

/**
 * A content-hashed asset never changes, so browsers keep it for good. Everything else (index.html, kontor.js, ...) keeps
 * its name across deploys, so browsers must fetch it again each time to pick up a new deploy. They cannot revalidate it
 * cheaply: jar entries carry one fixed Last-Modified, which would answer 304 for a changed file, so none is sent.
 */
private fun webCacheControl(path: String) =
    if (HASHED_WEB_ASSET.matches(path.substringAfterLast('/'))) "public, max-age=31536000, immutable" else "no-cache"

internal suspend fun io.ktor.server.application.ApplicationCall.respondError(status: HttpStatusCode, message: String, code: String? = null) =
    respond(status, ApiError(message, code))

/**
 * The numeric `{id}` path parameter, or null after answering 404 with [notFoundMessage] (an id that is not a number names
 * nothing). Use as `val id = call.pathId("Umsatz nicht gefunden") ?: return@put`.
 */
internal suspend fun io.ktor.server.application.ApplicationCall.pathId(notFoundMessage: String): Long? =
    parameters["id"]?.toLongOrNull() ?: run {
        respondError(HttpStatusCode.NotFound, notFoundMessage)
        null
    }

internal fun ResultRow.accountKind(): AccountKind? = this[Accounts.kind]?.let(AccountKind::valueOf)

private fun ResultRow.toAccountDto() = AccountDto(this[Accounts.id], this[Accounts.name], accountKind())

internal fun ResultRow.originalAmount(): OriginalAmountDto? {
    val minor = this[Transactions.originalAmountMinor] ?: return null
    val currency = this[Transactions.originalCurrency] ?: return null
    return OriginalAmountDto(minor, currency)
}

/** Stores [amount] (or removes it, when null) as the Transaction's Original Amount. */
internal fun UpdateBuilder<*>.setOriginalAmount(amount: OriginalAmountDto?) {
    this[Transactions.originalAmountMinor] = amount?.amountMinor
    this[Transactions.originalCurrency] = amount?.currency
}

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
        originalAmount = originalAmount(),
    )
}
