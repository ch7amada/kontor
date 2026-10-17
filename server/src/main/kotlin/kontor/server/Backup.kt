package kontor.server

import kontor.shared.BackupStatusDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Nightly backup of the SQLite database at [dbPath] into [dir] (the mounted volume, next to the live database).
 * Files are named `kontor-backup-<yyyy-MM-dd>.db`; the newest [keep] are kept.
 */
class BackupConfig(
    val dbPath: String,
    val dir: Path = Path.of(dbPath).toAbsolutePath().parent,
    val keep: Int = 7,
    val at: LocalTime = LocalTime(3, 0),
    val zone: TimeZone = TimeZone.of("Europe/Berlin"),
    val pollInterval: Duration = 1.minutes,
    /** After a failed attempt, wait this long before trying again. */
    val retryAfter: Duration = 1.hours,
)

private const val PREFIX = "kontor-backup-"
private const val SUFFIX = ".db"

private fun isBackup(path: Path) = path.fileName.toString().let { it.startsWith(PREFIX) && it.endsWith(SUFFIX) }

class BackupJob(private val config: BackupConfig, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(BackupJob::class.java)

    /** Starts from the newest backup on disk, so a restart doesn't make a good backup look like none. */
    @Volatile
    var status = BackupStatusDto(lastSuccessAt = newestBackupTime())
        private set

    private fun newestBackupTime(): Instant? = runCatching {
        Files.list(config.dir).use { files ->
            files.filter { isBackup(it) }.map { Files.getLastModifiedTime(it).toInstant() }.max(Comparator.naturalOrder())
                .map { Instant.fromEpochMilliseconds(it.toEpochMilli()) }.orElse(null)
        }
    }.getOrNull()

    fun start(scope: CoroutineScope) {
        scope.launch {
            while (isActive) {
                runIfDue()
                delay(config.pollInterval)
            }
        }
    }

    private suspend fun runIfDue() {
        val now = clock.now()
        val local = now.toLocalDateTime(config.zone)
        if (local.time < config.at) return
        val target = config.dir.resolve("$PREFIX${local.date}$SUFFIX")
        if (Files.exists(target)) return
        status.lastErrorAt?.let { if (now - it < config.retryAfter) return }
        try {
            withContext(Dispatchers.IO) {
                backUp(target)
                prune()
            }
            log.info("Database backup written to {}", target)
            status = BackupStatusDto(lastSuccessAt = now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("Database backup to {} failed", target, e)
            status = status.copy(lastErrorAt = now, lastError = e.message ?: e::class.simpleName)
        }
    }

    /** Deletes all but the newest [BackupConfig.keep] backups; the date in the name sorts chronologically. */
    private fun prune() {
        Files.list(config.dir).use { files ->
            files.filter { isBackup(it) }
                .sorted(Comparator.reverseOrder())
                .skip(config.keep.toLong())
                .forEach(Files::delete)
        }
    }

    /** Writes a consistent snapshot with `VACUUM INTO`, safe while the server keeps writing. */
    private fun backUp(target: Path) {
        val partial = target.resolveSibling(target.fileName.toString() + ".partial")
        Files.deleteIfExists(partial)
        // Raw JDBC: VACUUM cannot run inside a transaction, which Exposed's transaction {} always opens.
        DriverManager.getConnection("jdbc:sqlite:${config.dbPath}").use { conn ->
            conn.createStatement().use { it.execute("VACUUM INTO '${partial.toString().replace("'", "''")}'") }
        }
        Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE)
    }
}
