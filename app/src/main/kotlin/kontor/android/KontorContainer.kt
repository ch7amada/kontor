package kontor.android

import android.content.Context
import android.net.Uri
import kontor.core.DEFAULT_BANK_DOMAIN
import kontor.core.ImapMailbox
import kontor.core.KontorException
import kontor.core.KontorService
import kontor.core.PullResult
import kontor.core.initializeSchema
import kontor.core.validateKontorDatabaseFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Outcome of a manual refresh on Umsätze: optional email Pull plus re-applied Merchant Categories. */
data class RefreshResult(
    val pull: PullResult? = null,
    val categorized: Int = 0,
    val pullError: String? = null,
)

/**
 * Application-scoped container owning the local SQLite database, encrypted Mailbox configuration,
 * [KontorService], WorkManager scheduling, and database export/import.
 */
class KontorContainer(private val context: Context) {
    private val dbFile = File(context.filesDir, "kontor.db")
    private val configStore = MailboxConfigStore(context)
    private val dbLifecycleMutex = Mutex()

    @Volatile
    private var database: AndroidSqlDatabase = openAndInitialize(dbFile)

    @Volatile
    private var _service: KontorService = createService(database, configStore.load())

    val service: KontorService get() = _service

    private val _dataVersion = MutableStateFlow(0)

    /** Incremented after every local edit, Pull or database import so Compose screens reload immediately. */
    val dataVersion: StateFlow<Int> = _dataVersion.asStateFlow()

    @Volatile
    private var lastLaunchPullAt: Instant? = null

    init {
        if (configStore.load() != null) {
            PullWorker.schedule(context)
        }
    }

    fun notifyChanged() {
        _dataVersion.update { it + 1 }
    }

    fun mailboxConfig(): StoredMailboxConfig? = configStore.load()

    suspend fun saveMailboxConfig(config: StoredMailboxConfig) = withContext(Dispatchers.IO) {
        configStore.save(config)
        val saved = configStore.load() ?: config
        service.reconfigureMailbox(ImapMailbox(saved.toImapConfig()), saved.bankDomain)
        PullWorker.schedule(context)
        notifyChanged()
    }

    suspend fun clearMailboxConfig() = withContext(Dispatchers.IO) {
        configStore.clear()
        service.reconfigureMailbox(null, DEFAULT_BANK_DOMAIN)
        PullWorker.cancel(context)
        notifyChanged()
    }

    /** Runs a Pull now and notifies all screens. */
    suspend fun pull(): PullResult = dbLifecycleMutex.withLock {
        val result = service.pull()
        notifyChanged()
        result
    }

    /**
     * Pulls new emails when a Mailbox and at least one Import Rule are configured, applies every saved
     * Merchant Category to still-uncategorized Transactions, and reloads all screens.
     */
    suspend fun refreshTransactions(): RefreshResult {
        var pullResult: PullResult? = null
        var pullError: String? = null
        if (service.isMailboxConfigured) {
            val hasRules = withContext(Dispatchers.IO) { service.importRules().isNotEmpty() }
            if (hasRules) {
                try {
                    pullResult = dbLifecycleMutex.withLock { service.pull() }
                    pullError = service.status(checkConnection = false).mailbox.lastError
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    pullError = e.message?.takeIf { it.isNotBlank() } ?: "Abruf fehlgeschlagen."
                }
            }
        }
        val categorized = withContext(Dispatchers.IO) {
            dbLifecycleMutex.withLock { service.applyMerchantCategories() }
        }
        notifyChanged()
        return RefreshResult(pull = pullResult, categorized = categorized, pullError = pullError)
    }

    /** Runs a Pull if a Mailbox is configured and at least one Import Rule exists (used by WorkManager). */
    suspend fun pullIfConfiguredAndHasRules(): PullResult? {
        if (!service.isMailboxConfigured) return null
        val hasRules = withContext(Dispatchers.IO) { service.importRules().isNotEmpty() }
        if (!hasRules) return null
        return pull()
    }

    /** Runs a launch Pull, debounced so configuration changes (rotations) don't spam IMAP. */
    suspend fun pullOnAppOpen() {
        val now = Clock.System.now()
        val last = lastLaunchPullAt
        if (last != null && now - last < 60.seconds) return
        lastLaunchPullAt = now
        runCatching { pullIfConfiguredAndHasRules() }
    }

    /** Writes a consistent SQLite snapshot of the local database to [uri]. */
    suspend fun exportDatabaseTo(uri: Uri) = withContext(Dispatchers.IO) {
        dbLifecycleMutex.withLock {
            val temp = File.createTempFile("kontor-export-", ".db", context.cacheDir)
            try {
                database.exportSnapshot(temp.toPath())
                val out = context.contentResolver.openOutputStream(uri)
                    ?: throw KontorException("Export-Datei konnte nicht geöffnet werden.")
                out.use { output ->
                    temp.inputStream().use { input -> input.copyTo(output) }
                }
            } finally {
                temp.delete()
            }
        }
    }

    /**
     * Validates a SQLite database at [uri], replaces the local `kontor.db` (compatible with backups from this app
     * or the former Kontor server), upgrades schema and reconciles open Gaps, and reloads the UI.
     */
    suspend fun importDatabaseFrom(uri: Uri) = withContext(Dispatchers.IO) {
        dbLifecycleMutex.withLock {
            val temp = File.createTempFile("kontor-import-", ".db", context.cacheDir)
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw KontorException("Datei konnte nicht gelesen werden.")
                input.use { src -> temp.outputStream().use { dst -> src.copyTo(dst) } }

                validateKontorDatabaseFile(temp.toPath()) { AndroidSqlDatabase(it.toFile()) }

                // Replace the live database atomically once validated.
                database.close()
                File(dbFile.parentFile, "${dbFile.name}-wal").delete()
                File(dbFile.parentFile, "${dbFile.name}-shm").delete()
                Files.copy(temp.toPath(), dbFile.toPath(), StandardCopyOption.REPLACE_EXISTING)

                val reopened = openAndInitialize(dbFile)
                database = reopened
                _service = createService(reopened, configStore.load())
                notifyChanged()
            } finally {
                temp.delete()
                File(temp.parentFile, "${temp.name}-wal").delete()
                File(temp.parentFile, "${temp.name}-shm").delete()
            }
        }
    }

    private fun openAndInitialize(file: File): AndroidSqlDatabase =
        AndroidSqlDatabase(file).also { initializeSchema(it) }

    private fun createService(db: AndroidSqlDatabase, config: StoredMailboxConfig?): KontorService =
        KontorService(
            db = db,
            mailbox = config?.let { ImapMailbox(it.toImapConfig()) },
            bankDomain = config?.bankDomain ?: DEFAULT_BANK_DOMAIN,
        )
}
