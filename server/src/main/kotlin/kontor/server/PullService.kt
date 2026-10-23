package kontor.server

import io.ktor.server.application.Application
import kontor.shared.MailboxConnectionDto
import kontor.shared.MailboxStatusDto
import kontor.shared.PullResultDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The zone in which "the day an email arrived" is decided. */
internal val KONTOR_ZONE: TimeZone = TimeZone.of("Europe/Berlin")

/**
 * Pull: checks every Import Rule against the [Mailbox], records the Transaction Emails it has not seen,
 * labels them [IMPORTED_LABEL], then runs Extraction on everything pending.
 *
 * Pulls are single-flight (one at a time; a second caller waits for the first and then runs its own, which finds
 * nothing new). The unique Message-ID in the database is the backstop and the only deduplication record.
 */
class PullService(
    private val db: Database,
    private val mailbox: Mailbox,
    private val clock: Clock,
    private val bankDomain: String = DEFAULT_BANK_DOMAIN,
    /** Whether a Category Suggester is configured, so new Merchants' Transactions are queued for it. */
    private val queueSuggestions: Boolean = false,
) {
    private val log = LoggerFactory.getLogger(PullService::class.java)
    private val singleFlight = Mutex()

    @Volatile
    private var lastPullAt: Instant? = null

    @Volatile
    private var lastError: String? = null

    /** What the last Pull skipped for want of a DKIM pass for [bankDomain], and the domains those emails did pass for. */
    @Volatile
    private var lastSkipped: Pair<Int, List<String>> = 0 to emptyList()

    @Volatile
    private var lastConnectionCheck: Pair<Instant, MailboxConnectionDto>? = null

    /** Whether the Mailbox works right now. Checked at most every 30 seconds; in between the last result stands. */
    suspend fun connection(): MailboxConnectionDto {
        val now = clock.now()
        lastConnectionCheck?.let { (at, result) -> if (now - at < 30.seconds) return result }
        val result = withContext(Dispatchers.IO) {
            try {
                mailbox.checkConnection()
                MailboxConnectionDto(ok = true)
            } catch (e: Exception) {
                log.warn("Mailbox connection check failed", e)
                MailboxConnectionDto(ok = false, error = "Postfach nicht erreichbar: ${e.message ?: e::class.simpleName}")
            }
        }
        lastConnectionCheck = now to result
        return result
    }

    suspend fun pull(): PullResultDto = singleFlight.withLock {
        withContext(Dispatchers.IO) { runPull() }
    }

    fun status(): MailboxStatusDto = MailboxStatusDto(
        configured = true,
        lastPullAt = lastPullAt,
        lastError = lastError,
        reviewCount = reviewCount(db),
        lastSkippedDkim = lastSkipped.first,
        lastSkippedDomains = lastSkipped.second,
    )

    /** Pulls at startup and then whenever [PullSchedule.interval] has passed on the clock. */
    fun startSchedule(app: Application, schedule: PullSchedule) {
        app.launch {
            var last: Instant? = null
            while (isActive) {
                val now = clock.now()
                if (last == null || now - last >= schedule.interval) {
                    last = now
                    try {
                        pull()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log.error("Scheduled Pull failed", e)
                    }
                }
                delay(schedule.pollInterval)
            }
        }
    }

    private fun runPull(): PullResultDto {
        var newEmails = 0
        val skipped = mutableSetOf<String>()
        val skippedDomains = sortedSetOf<String>()
        var failure: String? = null

        val rules = transaction(db) { ImportRules.selectAll().orderBy(ImportRules.id).map { it.toRuleDto() } }
        for (rule in rules) {
            try {
                val messages = mailbox.list(rule.selectorType, rule.selector, rule.startDate)
                for (message in messages.sortedBy { it.receivedAt }) {
                    if (arrivedOn(message) < rule.startDate) continue
                    if (!message.dkimPass(bankDomain)) {
                        skippedDomains += message.dkimPassDomains.map { it.lowercase() }
                        if (skipped.add(message.messageId)) log.warn("Skipping {}: no DKIM pass for {} (DKIM passed for: {})", message.messageId, bankDomain, message.dkimPassDomains.ifEmpty { "no domain" })
                        continue
                    }
                    if (isRecorded(message.messageId)) continue
                    if (record(message, mailbox.fetchRaw(message), rule.accountId)) {
                        newEmails++
                        label(message)
                    }
                }
            } catch (e: Exception) {
                log.error("Pull failed for Import Rule {} ({} {})", rule.id, rule.selectorType, rule.selector, e)
                failure = "Postfach nicht erreichbar: ${e.message ?: e::class.simpleName}"
            }
        }

        val (transactions, unreadable) = extractPending()
        lastPullAt = clock.now()
        lastError = failure
        lastSkipped = skipped.size to skippedDomains.toList()
        return PullResultDto(newEmails, transactions, unreadable, skipped.size)
    }

    private fun arrivedOn(message: MailboxMessage): LocalDate = message.receivedAt.toLocalDateTime(KONTOR_ZONE).date

    private fun isRecorded(messageId: String) =
        transaction(db) { !ProcessedEmails.selectAll().where { ProcessedEmails.messageId eq messageId }.empty() }

    /** Records [message] as pending; false if its Message-ID was recorded already (a concurrent Pull got there first). */
    private fun record(message: MailboxMessage, raw: String, accountId: Long): Boolean = transaction(db) {
        ProcessedEmails.insertIgnore {
            it[messageId] = message.messageId
            it[receivedAt] = message.receivedAt.toString()
            it[state] = EmailState.PENDING.name
            it[ProcessedEmails.raw] = raw
            it[ProcessedEmails.accountId] = accountId
            it[recordedAt] = clock.now().toString()
        }.insertedCount > 0
    }

    private fun label(message: MailboxMessage) {
        try {
            mailbox.addLabel(message, IMPORTED_LABEL)
        } catch (e: Exception) {
            // Visibility only (ADR-0003): the Message-ID record is what prevents a second import.
            log.warn("Could not label {} {}", message.messageId, IMPORTED_LABEL, e)
        }
    }

    /** Runs Extraction on every pending email in received order; returns (Transactions created, emails sent to Review). */
    private fun extractPending(): Pair<Int, Int> {
        var created = 0
        var unreadable = 0
        val pending = transaction(db) {
            ProcessedEmails.selectAll().where { ProcessedEmails.state eq EmailState.PENDING.name }
                .orderBy(ProcessedEmails.receivedAt to SortOrder.ASC, ProcessedEmails.id to SortOrder.ASC)
                .map { row -> row[ProcessedEmails.id] to row }
        }
        for ((emailId, row) in pending) {
            val receivedAt = Instant.parse(row[ProcessedEmails.receivedAt])
            when (val result = extract(row[ProcessedEmails.raw])) {
                is Extraction.Readable -> {
                    transaction(db) {
                        applyExtraction(emailId, row[ProcessedEmails.accountId], receivedAt.toLocalDateTime(KONTOR_ZONE).date, result, clock.now(), queueSuggestions)
                    }
                    created += result.lines.size
                }
                Extraction.Unreadable -> {
                    log.warn("Transaction Email {} is unreadable; sent to Review", row[ProcessedEmails.messageId])
                    transaction(db) { setState(emailId, EmailState.IN_REVIEW) }
                    unreadable++
                }
            }
        }
        return created to unreadable
    }
}
