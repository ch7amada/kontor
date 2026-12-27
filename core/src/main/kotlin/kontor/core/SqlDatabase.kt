package kontor.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.time.Clock

/** One row returned by a [SqlSession.query]. Column indices are 0-based. */
interface SqlRow {
    fun getLong(index: Int): Long
    fun getLongOrNull(index: Int): Long?
    fun getString(index: Int): String
    fun getStringOrNull(index: Int): String?
}

/** Operations inside a database transaction. Parameter values may be [Long], [Int], [String] or null. */
interface SqlSession {
    fun exec(sql: String, vararg args: Any?)

    /** Runs an `INSERT` (or `INSERT OR IGNORE`) and returns the inserted row id, or `-1` if ignored. */
    fun insert(sql: String, vararg args: Any?): Long

    /** Runs an `UPDATE` or `DELETE` and returns the number of affected rows. */
    fun update(sql: String, vararg args: Any?): Int

    /** Runs a `SELECT` and maps every row. Do not pass null as a query parameter (use `IS NULL`). */
    fun <T> query(sql: String, vararg args: Any?, mapper: (SqlRow) -> T): List<T>
}

/** Platform-neutral SQLite database handle: Android `SQLiteDatabase` in the app, JDBC SQLite in JVM tests. */
interface SqlDatabase : AutoCloseable {
    fun <T> transaction(block: SqlSession.() -> T): T

    /** Runs a single SQL statement outside any transaction (e.g. `VACUUM INTO`). */
    fun execRaw(sql: String)
}

private val seededAccounts = listOf("Giro" to AccountKind.GIRO, "Bargeld" to AccountKind.CASH)
private val seededCategories =
    listOf("Lebensmittel", "Restaurant", "Transport", "Shopping", "Abos", "Wohnen", "Gesundheit", "Einkommen", "Sonstiges")

/**
 * Ensures the Kontor SQLite schema exists, upgrades older layouts in place (compatible with databases from the
 * former Kontor server), seeds Giro/Bargeld and default Categories on first start, and reconciles open Gaps.
 */
fun initializeSchema(db: SqlDatabase, clock: Clock = Clock.System) {
    db.transaction {
        val existingTables = query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.getString(0) }.toSet()
        val firstCategories = "category" !in existingTables

        exec(
            """
            CREATE TABLE IF NOT EXISTS account (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL UNIQUE,
                kind TEXT NULL
            )
            """.trimIndent(),
        )
        exec(
            """
            CREATE TABLE IF NOT EXISTS processed_email (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                message_id TEXT NOT NULL UNIQUE,
                received_at TEXT NOT NULL,
                state TEXT NOT NULL,
                raw TEXT NOT NULL,
                account_id BIGINT NOT NULL REFERENCES account(id),
                recorded_at TEXT NOT NULL
            )
            """.trimIndent(),
        )
        exec(
            """
            CREATE TABLE IF NOT EXISTS category (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL UNIQUE
            )
            """.trimIndent(),
        )
        exec(
            """
            CREATE TABLE IF NOT EXISTS merchant_category (
                merchant TEXT PRIMARY KEY,
                category_id BIGINT NOT NULL REFERENCES category(id)
            )
            """.trimIndent(),
        )
        exec(
            """
            CREATE TABLE IF NOT EXISTS transaction_ (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_id BIGINT NOT NULL REFERENCES account(id),
                date TEXT NOT NULL,
                amount_cents BIGINT NOT NULL,
                merchant TEXT NOT NULL,
                note TEXT NULL,
                origin TEXT NOT NULL,
                created_at TEXT NOT NULL,
                email_id BIGINT NULL REFERENCES processed_email(id),
                category_id BIGINT NULL REFERENCES category(id),
                suggestion TEXT NULL,
                original_amount_minor BIGINT NULL,
                original_currency TEXT NULL,
                category_exception INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        exec(
            """
            CREATE TABLE IF NOT EXISTS balance_snapshot (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_id BIGINT NOT NULL REFERENCES account(id),
                date TEXT NOT NULL,
                cents BIGINT NOT NULL,
                email_id BIGINT NOT NULL UNIQUE REFERENCES processed_email(id),
                booked_cents BIGINT NULL
            )
            """.trimIndent(),
        )
        exec(
            """
            CREATE TABLE IF NOT EXISTS gap (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_id BIGINT NOT NULL REFERENCES account(id),
                from_date TEXT NOT NULL,
                to_date TEXT NOT NULL,
                missing_cents BIGINT NOT NULL,
                state TEXT NOT NULL,
                email_id BIGINT NOT NULL UNIQUE REFERENCES processed_email(id),
                created_at TEXT NOT NULL,
                resolved_at TEXT NULL,
                filling_transaction_id BIGINT NULL REFERENCES transaction_(id)
            )
            """.trimIndent(),
        )
        exec(
            """
            CREATE TABLE IF NOT EXISTS import_rule (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                selector_type TEXT NOT NULL,
                selector TEXT NOT NULL,
                account_id BIGINT NOT NULL REFERENCES account(id),
                start_date TEXT NOT NULL
            )
            """.trimIndent(),
        )
        exec(
            """
            CREATE TABLE IF NOT EXISTS app_setting (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
            """.trimIndent(),
        )

        // Upgrade older databases that predate nullable columns.
        addColumnIfMissing("account", "kind", "TEXT NULL")
        addColumnIfMissing("transaction_", "email_id", "BIGINT NULL REFERENCES processed_email(id)")
        addColumnIfMissing("transaction_", "category_id", "BIGINT NULL REFERENCES category(id)")
        addColumnIfMissing("transaction_", "suggestion", "TEXT NULL")
        addColumnIfMissing("transaction_", "original_amount_minor", "BIGINT NULL")
        addColumnIfMissing("transaction_", "original_currency", "TEXT NULL")
        addColumnIfMissing("transaction_", "category_exception", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing("balance_snapshot", "booked_cents", "BIGINT NULL")
        addColumnIfMissing("gap", "resolved_at", "TEXT NULL")
        addColumnIfMissing("gap", "filling_transaction_id", "BIGINT NULL REFERENCES transaction_(id)")

        // Balances recorded before booked_cents existed get their sum from their Transactions.
        exec(
            "UPDATE balance_snapshot SET booked_cents = " +
                "(SELECT COALESCE(SUM(amount_cents), 0) FROM transaction_ WHERE transaction_.email_id = balance_snapshot.email_id) " +
                "WHERE booked_cents IS NULL",
        )
        // Clear any legacy LLM suggestion flags when importing a database from the old server.
        exec("UPDATE transaction_ SET suggestion = NULL WHERE suggestion IS NOT NULL")

        if (firstCategories) {
            seededCategories.forEach { category -> insert("INSERT INTO category (name) VALUES (?)", category) }
        }
        val accountCount = query("SELECT COUNT(*) FROM account") { it.getLong(0) }.single()
        if (accountCount == 0L) {
            seededAccounts.forEach { (name, kind) ->
                insert("INSERT INTO account (name, kind) VALUES (?, ?)", name, kind.name)
            }
        }
        // Accounts seeded before they had a kind get it by their seeded name.
        seededAccounts.forEach { (name, kind) ->
            update("UPDATE account SET kind = ? WHERE name = ? AND kind IS NULL", kind.name, name)
        }
        // Reconcile open Gaps against the reconstructed balance sequence (clears false Gaps from out-of-order emails).
        val now = clock.now()
        query("SELECT DISTINCT account_id FROM balance_snapshot") { it.getLong(0) }.forEach { accountId ->
            reconcileGaps(accountId, now)
        }
    }
}

private fun SqlSession.addColumnIfMissing(table: String, column: String, definition: String) {
    val existing = query("PRAGMA table_info($table)") { it.getString(1) }.toSet()
    if (column !in existing) exec("ALTER TABLE $table ADD COLUMN $column $definition")
}

/**
 * Writes a consistent standalone SQLite snapshot of [db] to [target] via `VACUUM INTO`, safe while the database is
 * open in WAL mode.
 */
fun exportDatabaseSnapshot(db: SqlDatabase, target: Path) {
    val partial = target.resolveSibling(target.fileName.toString() + ".partial")
    Files.deleteIfExists(partial)
    try {
        val escaped = partial.toAbsolutePath().toString().replace("'", "''")
        db.execRaw("VACUUM INTO '$escaped'")
        Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
    } catch (e: Exception) {
        Files.deleteIfExists(partial)
        throw e
    }
}

/**
 * Checks that a file looks like a valid Kontor SQLite database (header check + at least `account` and `transaction_`
 * tables). [open] opens a read/write handle to [file]; any SQLite error is turned into a German [KontorException].
 */
fun validateKontorDatabaseFile(file: Path, open: (Path) -> SqlDatabase) {
    val header = try {
        Files.newInputStream(file).use { input ->
            val buf = ByteArray(16)
            val read = input.read(buf)
            if (read < 16) "" else String(buf, Charsets.US_ASCII)
        }
    } catch (_: Exception) {
        ""
    }
    if (header != "SQLite format 3\u0000") {
        throw KontorException("Die ausgewählte Datei ist keine gültige SQLite-Datenbank.")
    }
    try {
        open(file).use { validateKontorDatabase(it) }
    } catch (e: KontorException) {
        throw e
    } catch (_: Exception) {
        throw KontorException("Die ausgewählte Datei ist keine gültige SQLite-Datenbank.")
    }
}

/** Checks that an opened SQLite database looks like a Kontor database (at least `account` and `transaction_`). */
fun validateKontorDatabase(db: SqlDatabase) {
    val tables = try {
        db.transaction { query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.getString(0) }.toSet() }
    } catch (_: Exception) {
        throw KontorException("Die ausgewählte Datei ist keine gültige SQLite-Datenbank.")
    }
    if ("account" !in tables || "transaction_" !in tables) {
        throw KontorException("Die ausgewählte Datei ist keine Kontor-Datenbank.")
    }
}
