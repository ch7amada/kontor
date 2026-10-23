package kontor.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kontor.shared.ConfirmSuggestionRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lowerCase
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** [Transactions.suggestion]: waiting for the Suggester. */
internal const val SUGGESTION_PENDING = "PENDING"

/** [Transactions.suggestion]: the Category is an unconfirmed Vorschlag. */
internal const val SUGGESTION_APPLIED = "SUGGESTED"

/** What a [CategorySuggester] answers when it has no confident suggestion. */
const val SUGGESTION_UNKNOWN = "unknown"

/**
 * The Category Suggester port: proposes a Category for a Merchant that has none yet. Implemented by the Ollama adapter
 * (ticket #10) and by a scripted fake in tests.
 *
 * Calls may block for a long time and are made one at a time from a background worker, never from a request or a Pull.
 */
interface CategorySuggester {
    /**
     * Returns one of [categoryNames] (exact spelling, or any case) or [SUGGESTION_UNKNOWN]. Anything else counts as
     * "unknown". Throws when the Suggester cannot answer (unreachable, timeout, ...); the worker then retries later.
     */
    fun suggest(merchant: String, categoryNames: List<String>): String
}

/**
 * How the suggestion worker paces itself.
 * @param pollInterval how often it looks for Merchants waiting for a suggestion.
 * @param baseBackoff the wait after a Merchant's first failure; it doubles with every further failure up to [maxBackoff].
 *   A failing Merchant is never given up on: it stays pending and is retried every [maxBackoff] for as long as it takes.
 */
class SuggestionSchedule(
    val pollInterval: Duration = 2.seconds,
    val baseBackoff: Duration = 30.seconds,
    val maxBackoff: Duration = 15.minutes,
)

/** What `GET /api/status` reports about suggestions. */
internal data class SuggestionStatus(
    val pending: Int,
    val unconfirmed: Int,
    val error: String?,
    val retryAt: Instant?,
)

/**
 * Category Suggestion: a background worker asks the [CategorySuggester] about one Merchant at a time and applies the answer
 * to that Merchant's pending Transactions with a "suggested" flag. Without a Suggester nothing is queued or asked, and
 * whatever an earlier run left queued is dropped at start.
 *
 * A failed Merchant stays pending and is retried after an exponentially growing wait measured on the [clock], capped at
 * [SuggestionSchedule.maxBackoff]; it is never abandoned, and other Merchants are not held back by it. The retry bookkeeping lives in memory: a
 * restart simply starts over.
 */
internal class SuggestionService(
    private val db: Database,
    private val suggester: CategorySuggester?,
    private val clock: Clock,
    private val schedule: SuggestionSchedule,
) {
    private class Failure(val count: Int, val nextAt: Instant, val error: String)

    private val log = LoggerFactory.getLogger(SuggestionService::class.java)
    private val failures = ConcurrentHashMap<String, Failure>()

    fun start(app: Application) {
        if (suggester == null) {
            // Left over from a run with a Suggester: nothing will answer them, and a later Suggester must not pick them up.
            transaction(db) { Transactions.update({ Transactions.suggestion eq SUGGESTION_PENDING }) { it[suggestion] = null } }
            return
        }
        app.launch {
            while (isActive) {
                val worked = try {
                    processNext(suggester)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.error("Suggestion worker failed", e)
                    false
                }
                // Idle, or every waiting Merchant is backing off: sleep rather than spin.
                if (!worked) delay(schedule.pollInterval)
            }
        }
    }

    fun status(): SuggestionStatus = transaction(db) {
        val pending = if (suggester == null) emptyList() else pendingMerchants()
        val waiting = pending.mapNotNull { failures[it] }.minByOrNull { it.nextAt }
        SuggestionStatus(
            pending = pending.size,
            unconfirmed = Transactions.selectAll().where { Transactions.suggestion eq SUGGESTION_APPLIED }.count().toInt(),
            error = waiting?.error,
            retryAt = waiting?.nextAt,
        )
    }

    /** Handles the first waiting Merchant that is not backing off; false if there was none. */
    private suspend fun processNext(suggester: CategorySuggester): Boolean {
        val now = clock.now()
        val merchant = transaction(db) { pendingMerchants() }
            .firstOrNull { (failures[it]?.nextAt ?: now) <= now } ?: return false

        // The Merchant may have got a Merchant Category since it was queued; then it is never asked about.
        val categoryNames = transaction(db) {
            val known = categoryForMerchant(merchant)
            if (known != null) {
                settleMerchant(merchant, known)
                return@transaction emptyList()
            }
            Categories.selectAll().orderBy(Categories.id).map { it[Categories.name] }
                .also { if (it.isEmpty()) giveUp(merchant) }
        }
        if (categoryNames.isEmpty()) return true

        val answer = try {
            withContext(Dispatchers.IO) { suggester.suggest(merchant, categoryNames) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordFailure(merchant, e)
            return true
        }
        failures.remove(merchant)
        transaction(db) { applyAnswer(merchant, answer) }
        return true
    }

    private fun recordFailure(merchant: String, e: Exception) {
        val count = (failures[merchant]?.count ?: 0) + 1
        log.warn("Category Suggester failed for Merchant {} (attempt {}); retrying later", merchant, count, e)
        // The exponent is bounded so the doubling cannot overflow; the cap is reached long before.
        val wait = minOf(schedule.baseBackoff * Math.pow(2.0, (count - 1).coerceAtMost(30).toDouble()), schedule.maxBackoff)
        failures[merchant] = Failure(count, clock.now() + wait, "Vorschlag fehlgeschlagen: ${e.message ?: e::class.simpleName}")
    }

    /**
     * Applies [answer] to the Merchant's still-pending Transactions only (and only while they are uncategorized): whatever the
     * owner did meanwhile, to the Transaction or to the Merchant, wins over a late answer.
     */
    private fun JdbcTransaction.applyAnswer(merchant: String, answer: String) {
        val known = categoryForMerchant(merchant)
        if (known != null) return settleMerchant(merchant, known)
        val category = Categories.selectAll().where { Categories.name.lowerCase() eq answer.trim().lowercase() }.singleOrNull()
        if (category == null || answer.trim().equals(SUGGESTION_UNKNOWN, ignoreCase = true)) return giveUp(merchant)
        Transactions.update({ pendingOf(merchant) and Transactions.categoryId.isNull() }) {
            it[categoryId] = category[Categories.id]
            it[suggestion] = SUGGESTION_APPLIED
        }
    }

    /** Leaves the Merchant's pending Transactions uncategorized and no longer waiting. */
    private fun JdbcTransaction.giveUp(merchant: String) {
        Transactions.update({ pendingOf(merchant) }) { it[suggestion] = null }
    }

    /** Distinct Merchants with pending Transactions, oldest first. */
    private fun JdbcTransaction.pendingMerchants(): List<String> =
        Transactions.selectAll().where { Transactions.suggestion eq SUGGESTION_PENDING }
            .orderBy(Transactions.id to SortOrder.ASC).map { it[Transactions.merchant] }.distinct()
}

private fun pendingOf(merchant: String) =
    (Transactions.merchant eq merchant) and (Transactions.suggestion eq SUGGESTION_PENDING)

/**
 * The owner decided [categoryId] for [merchant]: every Transaction of the Merchant still in the suggestion flow (waiting
 * for a suggestion, or carrying a Vorschlag) takes that Category and is settled. Transactions the owner already handled
 * are left alone.
 */
internal fun JdbcTransaction.settleMerchant(merchant: String, categoryId: Long) {
    Transactions.update({
        (Transactions.merchant eq merchant) and (Transactions.suggestion inList listOf(SUGGESTION_PENDING, SUGGESTION_APPLIED))
    }) {
        it[Transactions.categoryId] = categoryId
        it[suggestion] = null
    }
}

/**
 * The owner saved [current] with [newCategoryId] (the rule of `PUT /api/transactions/{id}`, called after the row is updated).
 * A changed Category, or any Category set on a Vorschlag (confirming it), makes that the Merchant Category and settles the
 * Merchant's other pending and suggested Transactions with it. A note-only save changes nothing here.
 */
internal fun JdbcTransaction.recordOwnerCategory(current: ResultRow, newCategoryId: Long?, merchant: String = current[Transactions.merchant]) {
    val wasVorschlag = current[Transactions.suggestion] == SUGGESTION_APPLIED
    val changed = newCategoryId != current[Transactions.categoryId]
    if (!changed && !wasVorschlag) return
    if (newCategoryId != null) {
        rememberMerchantCategory(merchant, newCategoryId)
        settleMerchant(merchant, newCategoryId)
    }
    Transactions.update({ Transactions.id eq current[Transactions.id] }) { it[suggestion] = null }
}

/** `GET /api/suggestions` lists the Transactions with an unconfirmed Vorschlag; `POST /api/suggestions/{id}/confirm` confirms or changes one. */
fun Route.suggestionRoutes(db: Database) {
    get("/suggestions") {
        call.respond(
            transaction(db) {
                Transactions.selectAll().where { Transactions.suggestion eq SUGGESTION_APPLIED }
                    .orderBy(Transactions.date to SortOrder.DESC, Transactions.id to SortOrder.DESC)
                    .map { it.toDto() }
            },
        )
    }
    post("/suggestions/{id}/confirm") {
        val id = call.pathId("Umsatz nicht gefunden") ?: return@post
        val request = call.receive<ConfirmSuggestionRequest>()
        val outcome = transaction(db) {
            val current = Transactions.selectAll().where { Transactions.id eq id }.singleOrNull()
                ?: return@transaction HttpStatusCode.NotFound to "Umsatz nicht gefunden"
            if (!categoryExists(request.categoryId)) return@transaction HttpStatusCode.NotFound to "Kategorie nicht gefunden"
            if (current[Transactions.suggestion] != SUGGESTION_APPLIED) {
                return@transaction HttpStatusCode.Conflict to "Dieser Umsatz hat keinen offenen Vorschlag"
            }
            Transactions.update({ Transactions.id eq id }) { it[categoryId] = request.categoryId }
            recordOwnerCategory(current, request.categoryId)
            HttpStatusCode.OK to Transactions.selectAll().where { Transactions.id eq id }.single().toDto()
        }
        val (status, body) = outcome
        if (status == HttpStatusCode.OK) call.respond(body as kontor.shared.TransactionDto) else call.respondError(status, body as String)
    }
}
