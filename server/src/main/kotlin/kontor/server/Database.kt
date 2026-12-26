package kontor.server

import kontor.shared.AccountKind
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock

object Accounts : Table("account") {
    val id = long("id").autoIncrement()
    val name = text("name").uniqueIndex()

    /** A [kontor.shared.AccountKind] name, so the apps find the Giro account without relying on its name. */
    val kind = text("kind").nullable()
    override val primaryKey = PrimaryKey(id)
}

object Transactions : Table("transaction_") {
    val id = long("id").autoIncrement()
    val accountId = long("account_id").references(Accounts.id)

    /** ISO-8601 local date, e.g. 2026-03-12. */
    val date = text("date")

    /** Signed euro cents: negative outgoing, positive incoming. Never a floating-point type. */
    val amountCents = long("amount_cents")
    val merchant = text("merchant")
    val note = text("note").nullable()

    /** `EMAIL` or `MANUAL`. */
    val origin = text("origin")

    /** ISO-8601 instant. */
    val createdAt = text("created_at")

    /** The Transaction Email this was extracted from; null for manual Transactions. */
    val emailId = long("email_id").references(ProcessedEmails.id).nullable()

    /** Null while uncategorized. */
    val categoryId = long("category_id").references(Categories.id).nullable()

    /**
     * Where the Transaction is in the Category Suggestion flow: [SUGGESTION_PENDING] (an imported Transaction whose
     * Merchant has no Merchant Category, waiting for the Suggester), [SUGGESTION_APPLIED] (its Category is an unconfirmed
     * Vorschlag) or null. Any choice by the owner sets it back to null, so a late suggestion never overwrites it.
     */
    val suggestion = text("suggestion").nullable()

    /** The Original Amount ([kontor.shared.OriginalAmountDto]): positive minor units and ISO currency code, both or neither. */
    val originalAmountMinor = long("original_amount_minor").nullable()
    val originalCurrency = text("original_currency").nullable()
    override val primaryKey = PrimaryKey(id)
}

object Categories : Table("category") {
    val id = long("id").autoIncrement()
    val name = text("name").uniqueIndex()
    override val primaryKey = PrimaryKey(id)
}

/** The Category the owner last gave a Merchant, keyed on the exact Merchant string. */
object MerchantCategories : Table("merchant_category") {
    val merchant = text("merchant")
    val categoryId = long("category_id").references(Categories.id)
    override val primaryKey = PrimaryKey(merchant)
}

/** States of a [ProcessedEmails] row. */
enum class EmailState { PENDING, EXTRACTED, IN_REVIEW, DISMISSED }

/** One Transaction Email Kontor has recorded. The unique Message-ID is the only deduplication mechanism (ADR-0003). */
object ProcessedEmails : Table("processed_email") {
    val id = long("id").autoIncrement()
    val messageId = text("message_id").uniqueIndex()

    /** ISO-8601 instant the email arrived in the Mailbox. */
    val receivedAt = text("received_at")

    /** An [EmailState] name. */
    val state = text("state")

    /** The complete raw message, kept for Review. */
    val raw = text("raw")

    /** The Account of the Import Rule that first matched the email. */
    val accountId = long("account_id").references(Accounts.id)

    /** ISO-8601 instant Kontor recorded it. */
    val recordedAt = text("recorded_at")
    override val primaryKey = PrimaryKey(id)
}

/** The Balance an Account had after a Transaction Email, as the email reported it. */
object BalanceSnapshots : Table("balance_snapshot") {
    val id = long("id").autoIncrement()
    val accountId = long("account_id").references(Accounts.id)

    /** ISO-8601 local date of the email. */
    val date = text("date")
    val cents = long("cents")
    val emailId = long("email_id").references(ProcessedEmails.id).uniqueIndex()

    /**
     * Signed euro cents: the sum of the Transactions Extraction read from the email, fixed at extraction time, so the
     * Gap check of a later recheck still sees what the bank reported after the owner deleted one of them. Nullable only
     * because columns can only be added as nullable; [openDatabase] backfills it, so it is never null after opening.
     */
    val bookedCents = long("booked_cents").nullable()
    override val primaryKey = PrimaryKey(id)
}

/** A Gap the Gap check found: Transactions that never arrived as emails. One per revealing email. */
object Gaps : Table("gap") {
    val id = long("id").autoIncrement()
    val accountId = long("account_id").references(Accounts.id)

    /** ISO-8601 local dates: the previous Balance's date and the revealing email's date. */
    val fromDate = text("from_date")
    val toDate = text("to_date")

    /** Signed euro cents: the new Balance minus (previous Balance + the email's Transactions). */
    val missingCents = long("missing_cents")

    /** A [kontor.shared.GapState] name. */
    val state = text("state")

    /** The Transaction Email whose Balance did not add up. */
    val emailId = long("email_id").references(ProcessedEmails.id).uniqueIndex()
    val createdAt = text("created_at")

    /** ISO-8601 instant it was filled or acknowledged. */
    val resolvedAt = text("resolved_at").nullable()
    val fillingTransactionId = long("filling_transaction_id").references(Transactions.id).nullable()
    override val primaryKey = PrimaryKey(id)
}

object ImportRules : Table("import_rule") {
    val id = long("id").autoIncrement()

    /** `LABEL` or `SENDER`. */
    val selectorType = text("selector_type")
    val selector = text("selector")
    val accountId = long("account_id").references(Accounts.id)

    /** ISO-8601 local date: the Backfill reaches back to here. */
    val startDate = text("start_date")
    override val primaryKey = PrimaryKey(id)
}

private val seededAccounts = listOf("Giro" to AccountKind.GIRO, "Bargeld" to AccountKind.CASH)
private val seededCategories =
    listOf("Lebensmittel", "Restaurant", "Transport", "Shopping", "Abos", "Wohnen", "Gesundheit", "Einkommen", "Sonstiges")

/** Opens (creating if needed) the SQLite database at [path] and seeds the Accounts Giro and Bargeld. */
fun openDatabase(path: String): Database {
    val db = Database.connect("jdbc:sqlite:$path?journal_mode=WAL&busy_timeout=5000&foreign_keys=on", "org.sqlite.JDBC")
    transaction(db) {
        // The defaults are seeded when the Category table is created, so a database from before Categories gets
        // them once, and an owner who deleted them all does not get them back on restart.
        val firstCategories = !Categories.exists()
        // Adds only new tables and nullable columns, which is all a Kontor release may do until there is a real migration tool.
        @Suppress("DEPRECATION")
        SchemaUtils.createMissingTablesAndColumns(
            Accounts, ProcessedEmails, Transactions, ImportRules, BalanceSnapshots, Gaps, Categories, MerchantCategories,
        )
        // Balances recorded before the booked sum was kept get it from their Transactions as they are now (the best
        // record there is); new ones store it at extraction time.
        exec(
            "UPDATE balance_snapshot SET booked_cents = " +
                "(SELECT COALESCE(SUM(amount_cents), 0) FROM transaction_ WHERE transaction_.email_id = balance_snapshot.email_id) " +
                "WHERE booked_cents IS NULL",
        )
        if (firstCategories) seededCategories.forEach { category -> Categories.insert { it[name] = category } }
        if (Accounts.selectAll().empty()) {
            seededAccounts.forEach { (account, accountKind) -> Accounts.insert { it[name] = account; it[kind] = accountKind.name } }
        }
        // Accounts seeded before they had a kind get it by their seeded name.
        seededAccounts.forEach { (account, accountKind) ->
            Accounts.update({ (Accounts.name eq account) and Accounts.kind.isNull() }) { it[kind] = accountKind.name }
        }
        // Reconcile open Gaps against the reconstructed balance sequence (clears false Gaps from out-of-order emails).
        val now = Clock.System.now()
        BalanceSnapshots.select(BalanceSnapshots.accountId).withDistinct().forEach { row ->
            reconcileGaps(row[BalanceSnapshots.accountId], now)
        }
    }
    return db
}
