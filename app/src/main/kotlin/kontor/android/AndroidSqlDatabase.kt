package kontor.android

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import kontor.core.SqlDatabase
import kontor.core.SqlRow
import kontor.core.SqlSession
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Android-native [SqlDatabase] backed by `android.database.sqlite.SQLiteDatabase`.
 * Uses WAL mode, foreign keys on, and serialized transactions so concurrent UI and WorkManager access stay safe.
 */
class AndroidSqlDatabase(private val file: File) : SqlDatabase {
    private val lock = Any()
    private val db: SQLiteDatabase = run {
        file.parentFile?.mkdirs()
        SQLiteDatabase.openDatabase(
            file.absolutePath,
            null,
            SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.OPEN_READWRITE,
        ).apply {
            enableWriteAheadLogging()
            rawQuery("PRAGMA busy_timeout = 5000", null).close()
            setForeignKeyConstraintsEnabled(true)
        }
    }

    override fun <T> transaction(block: SqlSession.() -> T): T = synchronized(lock) {
        db.beginTransactionNonExclusive()
        try {
            val result = AndroidSqlSession(db).block()
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    override fun execRaw(sql: String) {
        synchronized(lock) {
            db.execSQL(sql)
        }
    }

    /**
     * Writes a consistent standalone SQLite snapshot to [target]. Uses `VACUUM INTO` on Android 11+ (SQLite 3.27+);
     * on older Android versions falls back to a WAL checkpoint + atomic file copy while holding the database lock.
     */
    fun exportSnapshot(target: Path) = synchronized(lock) {
        val partial = target.resolveSibling(target.fileName.toString() + ".partial")
        Files.deleteIfExists(partial)
        try {
            try {
                val escaped = partial.toAbsolutePath().toString().replace("'", "''")
                db.execSQL("VACUUM INTO '$escaped'")
            } catch (_: Exception) {
                Files.deleteIfExists(partial)
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).close()
                Files.copy(file.toPath(), partial, StandardCopyOption.REPLACE_EXISTING)
            }
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            Files.deleteIfExists(partial)
            throw e
        }
    }

    override fun close() = synchronized(lock) {
        db.close()
    }

    private class AndroidSqlSession(private val db: SQLiteDatabase) : SqlSession {
        override fun exec(sql: String, vararg args: Any?) {
            if (args.isEmpty()) {
                db.execSQL(sql)
            } else {
                db.compileStatement(sql).use { stmt ->
                    bind(stmt, args)
                    stmt.execute()
                }
            }
        }

        override fun insert(sql: String, vararg args: Any?): Long =
            db.compileStatement(sql).use { stmt ->
                bind(stmt, args)
                stmt.executeInsert()
            }

        override fun update(sql: String, vararg args: Any?): Int =
            db.compileStatement(sql).use { stmt ->
                bind(stmt, args)
                stmt.executeUpdateDelete()
            }

        override fun <T> query(sql: String, vararg args: Any?, mapper: (SqlRow) -> T): List<T> {
            val selectionArgs = if (args.isEmpty()) null else Array(args.size) { i ->
                requireNotNull(args[i]) { "Null parameter in SELECT query; use IS NULL instead" }.toString()
            }
            return db.rawQuery(sql, selectionArgs).use { cursor ->
                val row = AndroidSqlRow(cursor)
                val out = ArrayList<T>(cursor.count)
                while (cursor.moveToNext()) out += mapper(row)
                out
            }
        }

        private fun bind(stmt: SQLiteStatement, args: Array<out Any?>) {
            args.forEachIndexed { index, value ->
                val pos = index + 1
                when (value) {
                    null -> stmt.bindNull(pos)
                    is Long -> stmt.bindLong(pos, value)
                    is Int -> stmt.bindLong(pos, value.toLong())
                    is String -> stmt.bindString(pos, value)
                    else -> throw IllegalArgumentException("Unsupported SQL arg type: ${value::class}")
                }
            }
        }
    }

    private class AndroidSqlRow(private val cursor: Cursor) : SqlRow {
        override fun getLong(index: Int): Long = cursor.getLong(index)
        override fun getLongOrNull(index: Int): Long? = if (cursor.isNull(index)) null else cursor.getLong(index)
        override fun getString(index: Int): String = cursor.getString(index)
        override fun getStringOrNull(index: Int): String? = if (cursor.isNull(index)) null else cursor.getString(index)
    }
}
