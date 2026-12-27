package kontor.core

import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import java.nio.file.Path
import java.text.Collator
import java.util.Locale
import java.util.Properties
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Instant

private val MONTH_PATTERN = Regex("""\d{4}-(0[1-9]|1[0-2])""")

private const val TRANSACTION_COLUMNS =
    "id, account_id, date, amount_cents, merchant, note, origin, created_at, category_id, email_id, original_amount_minor, original_currency, category_exception"

/**
 * The complete local domain service for Kontor: accounts, transactions, categories, merchant categories,
 * import rules, review, gaps, monthly overview, and IMAP email pulls.
 */
class KontorService(
    private val db: SqlDatabase,
    private val clock: Clock = Clock.System,
    mailbox: Mailbox? = null,
    bankDomain: String = DEFAULT_BANK_DOMAIN,
) {
    private val pullService = PullService(db, mailbox, clock, bankDomain)

    val isMailboxConfigured: Boolean get() = pullService.isConfigured

    fun reconfigureMailbox(mailbox: Mailbox?, bankDomain: String = DEFAULT_BANK_DOMAIN) {
        pullService.reconfigure(mailbox, bankDomain)
    }

    // --- Accounts -----------------------------------------------------------------------------------------------

    fun accounts(): List<Account> = db.transaction { listAccounts() }

    private fun SqlSession.listAccounts(): List<Account> =
        query("SELECT id, name, kind FROM account ORDER BY id ASC") { r ->
            Account(r.getLong(0), r.getString(1), r.getStringOrNull(2)?.let(AccountKind::valueOf))
        }

    private fun SqlSession.accountExists(id: Long): Boolean =
        query("SELECT 1 FROM account WHERE id = ? LIMIT 1", id) { it.getLong(0) }.isNotEmpty()

    // --- Transactions -------------------------------------------------------------------------------------------

    fun transactions(
        month: String? = null,
        categoryId: Long? = null,
        accountId: Long? = null,
        query: String? = null,
    ): List<Transaction> {
        val cleanMonth = month?.takeIf { it.isNotBlank() }
        if (cleanMonth != null && !MONTH_PATTERN.matches(cleanMonth)) {
            throw KontorException("Ungültiger Monat (erwartet: JJJJ-MM)", KontorErrorKind.BAD_REQUEST)
        }
        val needle = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        return db.transaction {
            val clauses = mutableListOf<String>()
            val args = mutableListOf<Any>()
            if (cleanMonth != null) {
                clauses += "date LIKE ?"
                args += "$cleanMonth-%"
            }
            if (categoryId != null) {
                clauses += "category_id = ?"
                args += categoryId
            }
            if (accountId != null) {
                clauses += "account_id = ?"
                args += accountId
            }
            val where = if (clauses.isEmpty()) "" else " WHERE " + clauses.joinToString(" AND ")
            query(
                "SELECT $TRANSACTION_COLUMNS FROM transaction_$where ORDER BY date DESC, id DESC",
                *args.toTypedArray(),
            ) { it.toTransaction() }
                .filter { tx ->
                    needle == null ||
                        tx.merchant.lowercase().contains(needle) ||
                        tx.note?.lowercase()?.contains(needle) == true
                }
        }
    }

    fun createTransaction(request: CreateTransactionRequest): Transaction {
        if (request.amountCents <= 0) throw KontorException("Der Betrag muss größer als 0 sein", KontorErrorKind.BAD_REQUEST)
        if (request.merchant.isBlank()) throw KontorException("Händler fehlt", KontorErrorKind.BAD_REQUEST)
        request.originalAmount?.let(::originalAmountProblem)?.let { throw KontorException(it, KontorErrorKind.BAD_REQUEST) }

        return db.transaction {
            if (!accountExists(request.accountId)) throw KontorException("Konto nicht gefunden", KontorErrorKind.NOT_FOUND)
            val signed = if (request.direction == Direction.OUT) -request.amountCents else request.amountCents
            val merchant = request.merchant.trim()
            val id = insert(
                "INSERT INTO transaction_ (account_id, date, amount_cents, merchant, note, origin, created_at, category_id, original_amount_minor, original_currency) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                request.accountId,
                request.date.toString(),
                signed,
                merchant,
                request.note?.takeIf { it.isNotBlank() },
                Origin.MANUAL.name,
                clock.now().toString(),
                categoryForMerchant(merchant),
                request.originalAmount?.amountMinor,
                request.originalAmount?.currency,
            )
            fillGapFor(request.accountId, signed, id, clock.now())
            findTransaction(id)
        }
    }

    fun updateTransaction(id: Long, request: UpdateTransactionRequest): Transaction {
        if (request.categoryId != null && request.clearCategory) {
            throw KontorException("Kategorie setzen und entfernen widerspricht sich", KontorErrorKind.BAD_REQUEST)
        }
        if (request.amountCents != null && request.amountCents <= 0) {
            throw KontorException("Der Betrag muss größer als 0 sein", KontorErrorKind.BAD_REQUEST)
        }
        if (request.merchant != null && request.merchant.isBlank()) {
            throw KontorException("Händler fehlt", KontorErrorKind.BAD_REQUEST)
        }
        if (request.originalAmount != null && request.clearOriginalAmount) {
            throw KontorException("Originalbetrag setzen und entfernen widerspricht sich", KontorErrorKind.BAD_REQUEST)
        }
        request.originalAmount?.let(::originalAmountProblem)?.let { throw KontorException(it, KontorErrorKind.BAD_REQUEST) }

        return db.transaction {
            val current = findTransactionOrNull(id)
                ?: throw KontorException("Umsatz nicht gefunden", KontorErrorKind.NOT_FOUND)
            if (request.categoryId != null && !categoryExists(request.categoryId)) {
                throw KontorException("Kategorie nicht gefunden", KontorErrorKind.NOT_FOUND)
            }

            val imported = current.origin == Origin.EMAIL
            val trimmedMerchant = request.merchant?.trim()
            if (imported) {
                val locked = buildList {
                    if (request.accountId != null && request.accountId != current.accountId) add("Konto")
                    if (request.date != null && request.date != current.date) add("Datum")
                    if (request.amountCents != null && request.amountCents != abs(current.amountCents)) add("Betrag")
                    if (request.direction != null && request.direction != current.direction) add("Richtung")
                    if (trimmedMerchant != null && trimmedMerchant != current.merchant) add("Händler")
                    if ((request.originalAmount != null && request.originalAmount != current.originalAmount) ||
                        (request.clearOriginalAmount && current.originalAmount != null)
                    ) {
                        add("Originalbetrag")
                    }
                }
                if (locked.isNotEmpty()) {
                    throw KontorException(
                        "${locked.joinToString(", ")} eines importierten Umsatzes lässt sich nicht ändern. Nur Kategorie und Notiz sind änderbar.",
                        KontorErrorKind.LOCKED,
                        IMPORTED_FIELD_LOCKED,
                    )
                }
            } else if (request.accountId != null && !accountExists(request.accountId)) {
                throw KontorException("Konto nicht gefunden", KontorErrorKind.NOT_FOUND)
            }

            val newCategory = when {
                request.clearCategory -> null
                request.categoryId != null -> request.categoryId
                else -> current.categoryId
            }
            val newException = request.categoryException ?: current.categoryException
            val newNote = if (request.note != null) request.note.trim().takeIf { it.isNotEmpty() } else current.note
            val newAccount = if (imported) current.accountId else request.accountId ?: current.accountId
            val newDate = if (imported) current.date else request.date ?: current.date
            val newMerchant = if (imported) current.merchant else trimmedMerchant ?: current.merchant
            val newOriginal = when {
                imported -> current.originalAmount
                request.clearOriginalAmount -> null
                else -> request.originalAmount ?: current.originalAmount
            }
            val newCents = if (imported) {
                current.amountCents
            } else {
                val magnitude = request.amountCents ?: abs(current.amountCents)
                if ((request.direction ?: current.direction) == Direction.OUT) -magnitude else magnitude
            }

            update(
                "UPDATE transaction_ SET category_id = ?, note = ?, account_id = ?, date = ?, amount_cents = ?, " +
                    "merchant = ?, original_amount_minor = ?, original_currency = ?, category_exception = ? WHERE id = ?",
                newCategory,
                newNote,
                newAccount,
                newDate.toString(),
                newCents,
                newMerchant,
                newOriginal?.amountMinor,
                newOriginal?.currency,
                if (newException) 1 else 0,
                id,
            )

            // Only an explicit Category change teaches the Merchant Category under the Merchant as saved.
            // Also fill in other still-uncategorized Transactions of the same Merchant whenever the
            // Category changed, or matches the Merchant's saved Merchant Category.
            // A Category Exception does neither; ending one counts as a Category change.
            val exceptionEnded = current.categoryException && !newException
            if (!newException && newCategory != null && (request.categoryId != null || exceptionEnded)) {
                if (newCategory != current.categoryId || exceptionEnded) {
                    rememberMerchantCategory(newMerchant, newCategory)
                    categorizeUncategorizedMerchantTransactions(newMerchant, newCategory)
                } else if (categoryForMerchant(newMerchant) == newCategory) {
                    categorizeUncategorizedMerchantTransactions(newMerchant, newCategory)
                }
            }
            if (!imported && (newAccount != current.accountId || newCents != current.amountCents)) {
                reopenGapsFilledBy(id)
                fillGapFor(newAccount, newCents, id, clock.now())
            }
            findTransaction(id)
        }
    }

    fun deleteTransaction(id: Long) {
        val removed = db.transaction {
            reopenGapsFilledBy(id)
            update("DELETE FROM transaction_ WHERE id = ?", id)
        }
        if (removed == 0) throw KontorException("Umsatz nicht gefunden", KontorErrorKind.NOT_FOUND)
    }

    // --- Categories & Merchant Categories -----------------------------------------------------------------------

    fun categories(): List<Category> = db.transaction {
        query("SELECT id, name FROM category ORDER BY id ASC") { Category(it.getLong(0), it.getString(1)) }
    }

    fun createCategory(name: String): Category {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw KontorException("Name der Kategorie fehlt", KontorErrorKind.BAD_REQUEST)
        return db.transaction {
            if (categoryNameTaken(trimmed, exceptId = null)) {
                throw KontorException("Diese Kategorie gibt es schon", KontorErrorKind.CONFLICT)
            }
            val id = insert("INSERT INTO category (name) VALUES (?)", trimmed)
            Category(id, trimmed)
        }
    }

    fun renameCategory(id: Long, name: String): Category {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw KontorException("Name der Kategorie fehlt", KontorErrorKind.BAD_REQUEST)
        return db.transaction {
            if (!categoryExists(id)) throw KontorException("Kategorie nicht gefunden", KontorErrorKind.NOT_FOUND)
            if (categoryNameTaken(trimmed, exceptId = id)) {
                throw KontorException("Diese Kategorie gibt es schon", KontorErrorKind.CONFLICT)
            }
            update("UPDATE category SET name = ? WHERE id = ?", trimmed, id)
            Category(id, trimmed)
        }
    }

    fun deleteCategory(id: Long) {
        val removed = db.transaction {
            update("UPDATE transaction_ SET category_id = NULL WHERE category_id = ?", id)
            update("DELETE FROM merchant_category WHERE category_id = ?", id)
            update("DELETE FROM category WHERE id = ?", id)
        }
        if (removed == 0) throw KontorException("Kategorie nicht gefunden", KontorErrorKind.NOT_FOUND)
    }

    fun merchantCategories(): List<MerchantCategory> = db.transaction {
        query("SELECT merchant, category_id FROM merchant_category") {
            MerchantCategory(it.getString(0), it.getLong(1))
        }.sortedWith(compareBy(germanOrder()) { it.merchant })
    }

    fun changeMerchantCategory(merchant: String, categoryId: Long): MerchantCategory = db.transaction {
        if (categoryForMerchant(merchant) == null) {
            throw KontorException("Händler-Kategorie nicht gefunden", KontorErrorKind.NOT_FOUND)
        }
        if (!categoryExists(categoryId)) {
            throw KontorException("Kategorie nicht gefunden", KontorErrorKind.NOT_FOUND)
        }
        rememberMerchantCategory(merchant, categoryId)
        categorizeUncategorizedMerchantTransactions(merchant, categoryId)
        MerchantCategory(merchant, categoryId)
    }

    fun removeMerchantCategory(merchant: String) {
        if (merchant.isEmpty()) throw KontorException("Händler fehlt", KontorErrorKind.BAD_REQUEST)
        val removed = db.transaction { update("DELETE FROM merchant_category WHERE merchant = ?", merchant) }
        if (removed == 0) throw KontorException("Händler-Kategorie nicht gefunden", KontorErrorKind.NOT_FOUND)
    }

    /**
     * Applies every saved Merchant Category to still-uncategorized Transactions of that Merchant,
     * returning the number of Transactions updated.
     */
    fun applyMerchantCategories(): Int = db.transaction { applySavedMerchantCategories() }

    // --- Import Rules -------------------------------------------------------------------------------------------

    fun importRules(): List<ImportRule> = db.transaction {
        query("SELECT id, selector_type, selector, account_id, start_date FROM import_rule ORDER BY id ASC") { it.toImportRule() }
    }

    fun createImportRule(request: ImportRuleRequest): ImportRule {
        val selector = request.selector.trim()
        if (selector.isEmpty()) throw KontorException("Bitte ein Label oder einen Absender angeben", KontorErrorKind.BAD_REQUEST)
        return db.transaction {
            if (!accountExists(request.accountId)) throw KontorException("Konto nicht gefunden", KontorErrorKind.NOT_FOUND)
            val id = insert(
                "INSERT INTO import_rule (selector_type, selector, account_id, start_date) VALUES (?, ?, ?, ?)",
                request.selectorType.name,
                selector,
                request.accountId,
                request.startDate.toString(),
            )
            query("SELECT id, selector_type, selector, account_id, start_date FROM import_rule WHERE id = ?", id) { it.toImportRule() }.single()
        }
    }

    fun updateImportRule(id: Long, request: ImportRuleRequest): ImportRule {
        val selector = request.selector.trim()
        if (selector.isEmpty()) throw KontorException("Bitte ein Label oder einen Absender angeben", KontorErrorKind.BAD_REQUEST)
        return db.transaction {
            val exists = query("SELECT 1 FROM import_rule WHERE id = ? LIMIT 1", id) { it.getLong(0) }.isNotEmpty()
            if (!exists) throw KontorException("Importregel nicht gefunden", KontorErrorKind.NOT_FOUND)
            if (!accountExists(request.accountId)) throw KontorException("Konto nicht gefunden", KontorErrorKind.NOT_FOUND)
            update(
                "UPDATE import_rule SET selector_type = ?, selector = ?, account_id = ?, start_date = ? WHERE id = ?",
                request.selectorType.name,
                selector,
                request.accountId,
                request.startDate.toString(),
                id,
            )
            query("SELECT id, selector_type, selector, account_id, start_date FROM import_rule WHERE id = ?", id) { it.toImportRule() }.single()
        }
    }

    fun deleteImportRule(id: Long) {
        val removed = db.transaction { update("DELETE FROM import_rule WHERE id = ?", id) }
        if (removed == 0) throw KontorException("Importregel nicht gefunden", KontorErrorKind.NOT_FOUND)
    }

    // --- Review (Prüfen) ----------------------------------------------------------------------------------------

    fun reviewCount(): Int = db.transaction {
        query("SELECT COUNT(*) FROM processed_email WHERE state = ?", EmailState.IN_REVIEW.name) { it.getLong(0) }.single().toInt()
    }

    fun reviewEmails(): List<ReviewEmail> = db.transaction {
        query(
            "SELECT id, received_at, account_id, raw FROM processed_email WHERE state = ? ORDER BY received_at ASC, id ASC",
            EmailState.IN_REVIEW.name,
        ) { r ->
            val raw = r.getString(3)
            val subject = runCatching { MimeMessage(Session.getInstance(Properties()), raw.byteInputStream(Charsets.UTF_8)).subject }.getOrNull()
            ReviewEmail(
                id = r.getLong(0),
                receivedAt = Instant.parse(r.getString(1)),
                accountId = r.getLong(2),
                subject = subject,
                text = (plainText(raw) ?: raw).trim(),
            )
        }
    }

    fun resolveEmail(id: Long, request: ResolveEmailRequest): List<Transaction> {
        when {
            request.transactions.isEmpty() -> throw KontorException("Mindestens ein Umsatz nötig", KontorErrorKind.BAD_REQUEST)
            request.transactions.any { it.amountCents <= 0 } ->
                throw KontorException("Der Betrag muss größer als 0 sein", KontorErrorKind.BAD_REQUEST)
            request.transactions.any { it.merchant.isBlank() } ->
                throw KontorException("Händler fehlt", KontorErrorKind.BAD_REQUEST)
        }
        request.transactions.firstNotNullOfOrNull { line -> line.originalAmount?.let(::originalAmountProblem) }
            ?.let { throw KontorException(it, KontorErrorKind.BAD_REQUEST) }

        return db.transaction {
            val state = emailState(id) ?: throw KontorException("E-Mail nicht gefunden", KontorErrorKind.NOT_FOUND)
            if (state != EmailState.IN_REVIEW) throw KontorException("E-Mail wurde bereits bearbeitet", KontorErrorKind.CONFLICT)
            if (!accountExists(request.accountId)) throw KontorException("Konto nicht gefunden", KontorErrorKind.NOT_FOUND)
            val now = clock.now()
            val created = request.transactions.map { line ->
                val signed = if (line.direction == Direction.OUT) -line.amountCents else line.amountCents
                val merchant = line.merchant.trim()
                val rowId = insert(
                    "INSERT INTO transaction_ (account_id, date, amount_cents, merchant, note, origin, created_at, category_id, email_id, original_amount_minor, original_currency) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    request.accountId,
                    line.date.toString(),
                    signed,
                    merchant,
                    line.note?.takeIf { it.isNotBlank() },
                    Origin.MANUAL.name,
                    now.toString(),
                    categoryForMerchant(merchant),
                    id,
                    line.originalAmount?.amountMinor,
                    line.originalAmount?.currency,
                )
                findTransaction(rowId)
            }
            setEmailState(id, EmailState.EXTRACTED)
            reconcileGaps(request.accountId, now)
            created
        }
    }

    fun dismissEmail(id: Long) {
        db.transaction {
            when (emailState(id)) {
                null -> throw KontorException("E-Mail nicht gefunden", KontorErrorKind.NOT_FOUND)
                EmailState.IN_REVIEW -> setEmailState(id, EmailState.DISMISSED)
                else -> throw KontorException("E-Mail wurde bereits bearbeitet", KontorErrorKind.CONFLICT)
            }
        }
    }

    // --- Gaps & Overview ----------------------------------------------------------------------------------------

    fun gaps(state: GapState? = null): List<Gap> = db.transaction { listGaps(state) }

    fun acknowledgeGap(id: Long): Gap = db.transaction {
        val gap = query("SELECT $GAP_COLUMNS FROM gap WHERE id = ?", id) { it.toGap() }.singleOrNull()
            ?: throw KontorException("Lücke nicht gefunden", KontorErrorKind.NOT_FOUND)
        if (gap.state == GapState.FILLED) {
            throw KontorException("Die Lücke ist bereits geschlossen", KontorErrorKind.CONFLICT)
        }
        if (gap.state == GapState.OPEN) {
            update(
                "UPDATE gap SET state = ?, resolved_at = ? WHERE id = ?",
                GapState.ACKNOWLEDGED.name,
                clock.now().toString(),
                id,
            )
        }
        query("SELECT $GAP_COLUMNS FROM gap WHERE id = ?", id) { it.toGap() }.single()
    }

    fun savedOverviewRange(): SpendingPeriod.CustomRange? = db.transaction { loadSavedOverviewRange() }

    fun saveOverviewRange(from: LocalDate, to: LocalDate): SpendingPeriod.CustomRange {
        if (from > to) {
            throw KontorException("Das Enddatum darf nicht vor dem Startdatum liegen.", KontorErrorKind.BAD_REQUEST)
        }
        val range = SpendingPeriod.CustomRange(from, to)
        db.transaction { storeOverviewRange(from, to) }
        return range
    }

    fun clearOverviewRange() {
        db.transaction { deleteOverviewRange() }
    }

    fun overview(month: YearMonth? = null): Overview {
        val current = currentMonth(clock)
        return db.transaction {
            val target = month?.let(SpendingPeriod::Month) ?: loadSavedOverviewRange() ?: SpendingPeriod.Month(current)
            val balances = listAccounts().map { currentBalance(it) }
            Overview(
                balances = balances,
                openGaps = listGaps(GapState.OPEN),
                spending = spendingFor(target, current),
            )
        }
    }

    // --- Mailbox status & Pull ----------------------------------------------------------------------------------

    suspend fun status(checkConnection: Boolean = true, forceConnectionCheck: Boolean = false): KontorStatus {
        val count = withContext(Dispatchers.IO) { reviewCount() }
        val connection = if (checkConnection) pullService.connection(forceRefresh = forceConnectionCheck) else null
        return KontorStatus(mailbox = pullService.status(count), mailboxConnection = connection)
    }

    suspend fun pull(): PullResult = pullService.pull()

    // --- Database export ----------------------------------------------------------------------------------------

    fun exportDatabase(target: Path) = exportDatabaseSnapshot(db, target)

    // --- Helpers ------------------------------------------------------------------------------------------------

    private fun SqlSession.categoryExists(id: Long): Boolean =
        query("SELECT 1 FROM category WHERE id = ? LIMIT 1", id) { it.getLong(0) }.isNotEmpty()

    private fun SqlSession.categoryNameTaken(name: String, exceptId: Long?): Boolean {
        val lower = name.lowercase()
        val rows = query("SELECT id, name FROM category") { it.getLong(0) to it.getString(1) }
        return rows.any { (id, existing) -> existing.lowercase() == lower && id != exceptId }
    }

    private fun SqlSession.emailState(id: Long): EmailState? =
        query("SELECT state FROM processed_email WHERE id = ?", id) { EmailState.valueOf(it.getString(0)) }.singleOrNull()

    private fun SqlSession.findTransaction(id: Long): Transaction =
        query("SELECT $TRANSACTION_COLUMNS FROM transaction_ WHERE id = ?", id) { it.toTransaction() }.single()

    private fun SqlSession.findTransactionOrNull(id: Long): Transaction? =
        query("SELECT $TRANSACTION_COLUMNS FROM transaction_ WHERE id = ?", id) { it.toTransaction() }.singleOrNull()

    private fun SqlRow.toTransaction(): Transaction {
        val cents = getLong(3)
        val minor = getLongOrNull(10)
        val currency = getStringOrNull(11)
        return Transaction(
            id = getLong(0),
            accountId = getLong(1),
            date = LocalDate.parse(getString(2)),
            amountCents = cents,
            direction = if (cents < 0) Direction.OUT else Direction.IN,
            merchant = getString(4),
            note = getStringOrNull(5),
            origin = Origin.valueOf(getString(6)),
            createdAt = Instant.parse(getString(7)),
            categoryId = getLongOrNull(8),
            emailId = getLongOrNull(9),
            originalAmount = if (minor != null && currency != null) OriginalAmount(minor, currency) else null,
            categoryException = getLong(12) != 0L,
        )
    }

    private fun SqlRow.toImportRule() = ImportRule(
        id = getLong(0),
        selectorType = SelectorType.valueOf(getString(1)),
        selector = getString(2),
        accountId = getLong(3),
        startDate = LocalDate.parse(getString(4)),
    )

    private fun germanOrder(): Collator = Collator.getInstance(Locale.GERMAN).apply { strength = Collator.SECONDARY }
}
