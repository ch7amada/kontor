package kontor.core

import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/**
 * JDBC-backed [SqlDatabase] used by JVM unit tests in `:core`. Mirrors Android's `SQLiteDatabase` semantics
 * (WAL mode, foreign keys on, busy timeout 5 s, serialized transactions).
 */
class JdbcSqlDatabase(private val path: Path) : SqlDatabase {
    private val lock = Any()
    private val connection: Connection = DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").apply {
        createStatement().use { stmt ->
            stmt.execute("PRAGMA journal_mode = WAL")
            stmt.execute("PRAGMA busy_timeout = 5000")
            stmt.execute("PRAGMA foreign_keys = ON")
        }
        autoCommit = false
    }

    override fun <T> transaction(block: SqlSession.() -> T): T = synchronized(lock) {
        val session = JdbcSession(connection)
        try {
            val result = session.block()
            connection.commit()
            result
        } catch (t: Throwable) {
            runCatching { connection.rollback() }
            throw t
        }
    }

    override fun execRaw(sql: String) {
        synchronized(lock) {
            // VACUUM INTO cannot run inside a transaction; use a short autocommit connection on the same file.
            DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { conn ->
                conn.createStatement().use { it.execute(sql) }
            }
        }
    }

    override fun close() = synchronized(lock) {
        connection.close()
    }

    private class JdbcSession(private val connection: Connection) : SqlSession {
        override fun exec(sql: String, vararg args: Any?) {
            connection.prepareStatement(sql).use { stmt ->
                bind(stmt, args)
                stmt.execute()
            }
        }

        override fun insert(sql: String, vararg args: Any?): Long {
            connection.prepareStatement(sql).use { stmt ->
                bind(stmt, args)
                val inserted = stmt.executeUpdate()
                if (inserted == 0) return -1L
            }
            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT last_insert_rowid()").use { rs ->
                    rs.next()
                    return rs.getLong(1)
                }
            }
        }

        override fun update(sql: String, vararg args: Any?): Int =
            connection.prepareStatement(sql).use { stmt ->
                bind(stmt, args)
                stmt.executeUpdate()
            }

        override fun <T> query(sql: String, vararg args: Any?, mapper: (SqlRow) -> T): List<T> =
            connection.prepareStatement(sql).use { stmt ->
                bind(stmt, args)
                stmt.executeQuery().use { rs ->
                    val row = JdbcRow(rs)
                    val out = mutableListOf<T>()
                    while (rs.next()) out += mapper(row)
                    out
                }
            }

        private fun bind(stmt: PreparedStatement, args: Array<out Any?>) {
            args.forEachIndexed { index, value ->
                val pos = index + 1
                when (value) {
                    null -> stmt.setNull(pos, Types.NULL)
                    is Long -> stmt.setLong(pos, value)
                    is Int -> stmt.setInt(pos, value)
                    is String -> stmt.setString(pos, value)
                    else -> throw IllegalArgumentException("Unsupported SQL arg type: ${value::class}")
                }
            }
        }
    }

    private class JdbcRow(private val rs: ResultSet) : SqlRow {
        override fun getLong(index: Int): Long = rs.getLong(index + 1)
        override fun getLongOrNull(index: Int): Long? {
            val value = rs.getLong(index + 1)
            return if (rs.wasNull()) null else value
        }

        override fun getString(index: Int): String = rs.getString(index + 1)
        override fun getStringOrNull(index: Int): String? = rs.getString(index + 1)
    }
}
