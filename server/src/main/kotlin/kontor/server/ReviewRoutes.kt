package kontor.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kontor.shared.Direction
import kontor.shared.Origin
import kontor.shared.ResolveEmailRequest
import kontor.shared.ReviewEmailDto
import kontor.shared.TransactionDto
import kontor.shared.originalAmountProblem
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.Properties
import kotlin.time.Clock
import kotlin.time.Instant

/** The number of Transaction Emails waiting in Review. The one place this is counted: `GET /api/status` (`mailbox.reviewCount`) serves it to the apps. */
fun reviewCount(db: Database): Int = transaction(db) {
    ProcessedEmails.selectAll().where { ProcessedEmails.state eq EmailState.IN_REVIEW.name }.count().toInt()
}

/**
 * Review: emails Extraction could not read. The owner either enters their Transactions by hand or Dismisses the email;
 * both end the email's time in Review for good (it stays recorded, so a Pull never imports it again).
 *
 * Transactions entered for an email are plain manual Transactions ([Origin.MANUAL], fully editable under the
 * manual-Transaction rules) that additionally carry the email's id in `emailId`.
 * The email becomes [EmailState.EXTRACTED]; no Balance is recorded because none was read. The Gap check counts these
 * Transactions towards the next Balance on their Account, which is therefore re-checked right away (see [recheckAfterReview]).
 */
fun Route.reviewRoutes(db: Database, clock: Clock) {
    get("/review/emails") {
        call.respond(
            transaction(db) {
                ProcessedEmails.selectAll().where { ProcessedEmails.state eq EmailState.IN_REVIEW.name }
                    .orderBy(ProcessedEmails.receivedAt to SortOrder.ASC, ProcessedEmails.id to SortOrder.ASC)
                    .map { it.toReviewDto() }
            },
        )
    }
    post("/review/emails/{id}/transactions") {
        val id = call.parameters["id"]?.toLongOrNull() ?: return@post call.respondError(HttpStatusCode.NotFound, "E-Mail nicht gefunden")
        val request = call.receive<ResolveEmailRequest>()
        when {
            request.transactions.isEmpty() -> return@post call.respondError(HttpStatusCode.BadRequest, "Mindestens ein Umsatz nötig")
            request.transactions.any { it.amountCents <= 0 } ->
                return@post call.respondError(HttpStatusCode.BadRequest, "Der Betrag muss größer als 0 sein")
            request.transactions.any { it.merchant.isBlank() } -> return@post call.respondError(HttpStatusCode.BadRequest, "Händler fehlt")
        }
        request.transactions.firstNotNullOfOrNull { line -> line.originalAmount?.let(::originalAmountProblem) }
            ?.let { return@post call.respondError(HttpStatusCode.BadRequest, it) }
        val outcome = transaction(db) {
            val state = emailState(id) ?: return@transaction ReviewOutcome.EmailMissing
            if (state != EmailState.IN_REVIEW) return@transaction ReviewOutcome.NotInReview
            if (Accounts.selectAll().where { Accounts.id eq request.accountId }.empty()) return@transaction ReviewOutcome.AccountMissing
            val created = request.transactions.map { line ->
                val rowId = Transactions.insert {
                    it[accountId] = request.accountId
                    it[date] = line.date.toString()
                    it[amountCents] = if (line.direction == Direction.OUT) -line.amountCents else line.amountCents
                    it[merchant] = line.merchant.trim()
                    it[note] = line.note?.takeIf { n -> n.isNotBlank() }
                    it[origin] = Origin.MANUAL.name
                    it[createdAt] = clock.now().toString()
                    it[emailId] = id
                    it.setOriginalAmount(line.originalAmount)
                }[Transactions.id]
                Transactions.selectAll().where { Transactions.id eq rowId }.single().toDto()
            }
            setState(id, EmailState.EXTRACTED)
            recheckAfterReview(request.accountId, id, clock.now())
            ReviewOutcome.Resolved(created)
        }
        when (outcome) {
            ReviewOutcome.EmailMissing -> call.respondError(HttpStatusCode.NotFound, "E-Mail nicht gefunden")
            ReviewOutcome.NotInReview -> call.respondError(HttpStatusCode.Conflict, "E-Mail wurde bereits bearbeitet")
            ReviewOutcome.AccountMissing -> call.respondError(HttpStatusCode.NotFound, "Konto nicht gefunden")
            is ReviewOutcome.Resolved -> call.respond(HttpStatusCode.Created, outcome.transactions)
        }
    }
    post("/review/emails/{id}/dismiss") {
        val id = call.parameters["id"]?.toLongOrNull() ?: return@post call.respondError(HttpStatusCode.NotFound, "E-Mail nicht gefunden")
        val outcome = transaction(db) {
            when (emailState(id)) {
                null -> ReviewOutcome.EmailMissing
                EmailState.IN_REVIEW -> ReviewOutcome.Resolved(emptyList()).also { setState(id, EmailState.DISMISSED) }
                else -> ReviewOutcome.NotInReview
            }
        }
        when (outcome) {
            ReviewOutcome.EmailMissing -> call.respondError(HttpStatusCode.NotFound, "E-Mail nicht gefunden")
            ReviewOutcome.NotInReview -> call.respondError(HttpStatusCode.Conflict, "E-Mail wurde bereits bearbeitet")
            else -> call.respond(HttpStatusCode.NoContent)
        }
    }
}

private sealed interface ReviewOutcome {
    data object EmailMissing : ReviewOutcome
    data object NotInReview : ReviewOutcome
    data object AccountMissing : ReviewOutcome
    data class Resolved(val transactions: List<TransactionDto>) : ReviewOutcome
}

private fun emailState(id: Long): EmailState? =
    ProcessedEmails.selectAll().where { ProcessedEmails.id eq id }.singleOrNull()?.let { EmailState.valueOf(it[ProcessedEmails.state]) }

private fun ResultRow.toReviewDto(): ReviewEmailDto {
    val raw = this[ProcessedEmails.raw]
    val subject = runCatching { MimeMessage(Session.getInstance(Properties()), raw.byteInputStream(Charsets.UTF_8)).subject }.getOrNull()
    return ReviewEmailDto(
        id = this[ProcessedEmails.id],
        receivedAt = Instant.parse(this[ProcessedEmails.receivedAt]),
        accountId = this[ProcessedEmails.accountId],
        subject = subject,
        text = (plainText(raw) ?: raw).trim(),
    )
}
