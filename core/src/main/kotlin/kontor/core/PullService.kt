package kontor.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.util.logging.Level
import java.util.logging.Logger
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
    private val db: SqlDatabase,
    mailbox: Mailbox? = null,
    private val clock: Clock = Clock.System,
    bankDomain: String = DEFAULT_BANK_DOMAIN,
) {
    private val log = Logger.getLogger(PullService::class.java.name)
    private val singleFlight = Mutex()

    @Volatile
    private var mailbox: Mailbox? = mailbox

    @Volatile
    private var bankDomain: String = normalizeBankDomain(bankDomain)

    @Volatile
    private var lastPullAt: Instant? = null

    @Volatile
    private var lastError: String? = null

    /** What the last Pull skipped for want of a DKIM pass for [bankDomain], and the domains those emails did pass for. */
    @Volatile
    private var lastSkipped: Pair<Int, List<String>> = 0 to emptyList()

    @Volatile
    private var lastConnectionCheck: Pair<Instant, MailboxConnection>? = null

    val isConfigured: Boolean get() = mailbox != null

    /** Updates the Mailbox and bank domain at runtime (e.g. after editing Postfach settings in Einstellungen). */
    fun reconfigure(mailbox: Mailbox?, bankDomain: String = DEFAULT_BANK_DOMAIN) {
        this.mailbox = mailbox
        this.bankDomain = normalizeBankDomain(bankDomain)
        this.lastConnectionCheck = null
        if (mailbox == null) {
            this.lastError = null
            this.lastSkipped = 0 to emptyList()
        }
    }

    /** Whether the Mailbox works right now. Checked at most every 30 seconds; null when no Mailbox is configured. */
    suspend fun connection(forceRefresh: Boolean = false): MailboxConnection? {
        val currentMailbox = mailbox ?: return null
        val now = clock.now()
        if (!forceRefresh) {
            lastConnectionCheck?.let { (at, result) -> if (now - at < 30.seconds) return result }
        }
        val result = withContext(Dispatchers.IO) {
            try {
                currentMailbox.checkConnection()
                MailboxConnection(ok = true)
            } catch (e: Exception) {
                log.log(Level.WARNING, "Mailbox connection check failed", e)
                MailboxConnection(ok = false, error = "Postfach nicht erreichbar: ${e.message ?: e::class.simpleName}")
            }
        }
        lastConnectionCheck = now to result
        return result
    }

    suspend fun pull(): PullResult {
        val currentMailbox = mailbox
            ?: throw KontorException("Kein Postfach konfiguriert", KontorErrorKind.UNCONFIGURED)
        val currentDomain = bankDomain
        return singleFlight.withLock {
            withContext(Dispatchers.IO) { runPull(currentMailbox, currentDomain) }
        }
    }

    fun status(reviewCount: Int): MailboxStatus = MailboxStatus(
        configured = mailbox != null,
        lastPullAt = lastPullAt,
        lastError = lastError,
        reviewCount = reviewCount,
        lastSkippedDkim = lastSkipped.first,
        lastSkippedDomains = lastSkipped.second,
    )

    private fun runPull(currentMailbox: Mailbox, currentDomain: String): PullResult {
        var newEmails = 0
        val skipped = mutableSetOf<String>()
        val skippedDomains = sortedSetOf<String>()
        var failure: String? = null

        val rules = db.transaction {
            query("SELECT id, selector_type, selector, account_id, start_date FROM import_rule ORDER BY id ASC") { r ->
                ImportRule(
                    id = r.getLong(0),
                    selectorType = SelectorType.valueOf(r.getString(1)),
                    selector = r.getString(2),
                    accountId = r.getLong(3),
                    startDate = LocalDate.parse(r.getString(4)),
                )
            }
        }
        for (rule in rules) {
            try {
                val messages = currentMailbox.list(rule.selectorType, rule.selector, rule.startDate)
                for (message in messages.sortedBy { it.receivedAt }) {
                    if (arrivedOn(message) < rule.startDate) continue
                    if (!message.dkimPass(currentDomain)) {
                        skippedDomains += message.dkimPassDomains.map { it.lowercase() }
                        if (skipped.add(message.messageId)) {
                            log.warning(
                                "Skipping ${message.messageId}: no DKIM pass for $currentDomain " +
                                    "(DKIM passed for: ${message.dkimPassDomains.ifEmpty { "no domain" }})",
                            )
                        }
                        continue
                    }
                    if (isRecorded(message.messageId)) continue
                    if (record(message, currentMailbox.fetchRaw(message), rule.accountId)) {
                        newEmails++
                        label(currentMailbox, message)
                    }
                }
            } catch (e: Exception) {
                log.log(Level.SEVERE, "Pull failed for Import Rule ${rule.id} (${rule.selectorType} ${rule.selector})", e)
                failure = "Postfach nicht erreichbar: ${e.message ?: e::class.simpleName}"
            }
        }

        val (transactions, unreadable) = extractPending()
        lastPullAt = clock.now()
        lastError = failure
        lastSkipped = skipped.size to skippedDomains.toList()
        return PullResult(newEmails, transactions, unreadable, skipped.size)
    }

    private fun arrivedOn(message: MailboxMessage): LocalDate = message.receivedAt.toLocalDateTime(KONTOR_ZONE).date

    private fun isRecorded(messageId: String): Boolean = db.transaction {
        query("SELECT 1 FROM processed_email WHERE message_id = ? LIMIT 1", messageId) { it.getLong(0) }.isNotEmpty()
    }

    /** Records [message] as pending; false if its Message-ID was recorded already (a concurrent Pull got there first). */
    private fun record(message: MailboxMessage, raw: String, accountId: Long): Boolean = db.transaction {
        insert(
            "INSERT OR IGNORE INTO processed_email (message_id, received_at, state, raw, account_id, recorded_at) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
            message.messageId,
            message.receivedAt.toString(),
            EmailState.PENDING.name,
            raw,
            accountId,
            clock.now().toString(),
        ) != -1L
    }

    private fun label(currentMailbox: Mailbox, message: MailboxMessage) {
        try {
            currentMailbox.addLabel(message, IMPORTED_LABEL)
        } catch (e: Exception) {
            log.log(Level.WARNING, "Could not label ${message.messageId} $IMPORTED_LABEL", e)
        }
    }

    private class PendingEmail(
        val id: Long,
        val messageId: String,
        val receivedAt: Instant,
        val raw: String,
        val accountId: Long,
    )

    private fun extractPending(): Pair<Int, Int> {
        var created = 0
        var unreadable = 0
        val pending = db.transaction {
            query(
                "SELECT id, message_id, received_at, raw, account_id FROM processed_email " +
                    "WHERE state = ? ORDER BY received_at ASC, id ASC",
                EmailState.PENDING.name,
            ) { r ->
                PendingEmail(r.getLong(0), r.getString(1), Instant.parse(r.getString(2)), r.getString(3), r.getLong(4))
            }
        }
        for (email in pending) {
            when (val result = extract(email.raw)) {
                is Extraction.Readable -> {
                    db.transaction {
                        applyExtraction(email.id, email.accountId, email.receivedAt.toLocalDateTime(KONTOR_ZONE).date, result, clock.now())
                    }
                    created += result.lines.size
                }
                Extraction.Unreadable -> {
                    log.warning("Transaction Email ${email.messageId} is unreadable; sent to Review")
                    db.transaction { setEmailState(email.id, EmailState.IN_REVIEW) }
                    unreadable++
                }
            }
        }
        return created to unreadable
    }
}

fun normalizeBankDomain(raw: String?): String =
    raw?.trim()?.trimStart('.')?.lowercase()?.takeIf { it.isNotEmpty() } ?: DEFAULT_BANK_DOMAIN
