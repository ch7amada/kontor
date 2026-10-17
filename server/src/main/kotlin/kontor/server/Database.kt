package kontor.server

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

object Accounts : Table("account") {
    val id = long("id").autoIncrement()
    val name = text("name").uniqueIndex()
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

private val seededAccounts = listOf("Giro", "Bargeld")

/** Opens (creating if needed) the SQLite database at [path] and seeds the Accounts Giro and Bargeld. */
fun openDatabase(path: String): Database {
    val db = Database.connect("jdbc:sqlite:$path?journal_mode=WAL&busy_timeout=5000&foreign_keys=on", "org.sqlite.JDBC")
    transaction(db) {
        SchemaUtils.create(Accounts, Transactions, ImportRules)
        if (Accounts.selectAll().empty()) {
            seededAccounts.forEach { account -> Accounts.insert { it[name] = account } }
        }
    }
    return db
}
