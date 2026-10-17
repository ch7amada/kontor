package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.BackupStatusDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.Direction
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyTo
import kotlin.io.path.deleteRecursively
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

@OptIn(ExperimentalPathApi::class)
class BackupApiTest {
    // 02:00 Europe/Berlin: before the nightly backup time (03:00).
    private val beforeNightly = Instant.parse("2026-03-14T01:00:00Z")

    // 05:00 Europe/Berlin on the same day: past it.
    private val afterNightly = Instant.parse("2026-03-14T04:00:00Z")

    /** A fresh data directory (the "mounted volume") with the live database in it. */
    private fun volumeTest(start: Instant, block: suspend TestKontor.(volume: Path) -> Unit) {
        val volume = Files.createTempDirectory("kontor-volume")
        try {
            val db = volume.resolve("kontor.db")
            val config = BackupConfig(db.toString(), volume, pollInterval = 5.milliseconds)
            runServer(db, TestClock(start), config) { block(volume) }
        } finally {
            volume.deleteRecursively()
        }
    }

    private fun Path.backups() = listDirectoryEntries("kontor-backup-*").map { it.name }.sorted()

    private suspend fun TestKontor.status(): StatusDto = client.get("/api/status").body()

    private suspend fun TestKontor.awaitStatus(what: String, until: (StatusDto) -> Boolean): StatusDto {
        repeat(600) {
            val s = status()
            if (until(s)) return s
            withContext(Dispatchers.Default) { delay(10) }
        }
        error("timed out waiting for: $what; status = ${status()}")
    }

    private suspend fun TestKontor.addCash(merchant: String) {
        val bargeld = client.get("/api/accounts").body<List<AccountDto>>().single { it.name == "Bargeld" }
        client.post("/api/transactions") {
            contentType(ContentType.Application.Json)
            setBody(CreateTransactionRequest(bargeld.id, LocalDate(2026, 3, 12), 1250, Direction.OUT, merchant))
        }
    }

    @Test
    fun noBackupBeforeNightlyTimeThenOneAppearsAfterIt() = volumeTest(beforeNightly) { volume ->
        addCash("Bäckerei Schmidt")
        assertNull(status().backup.lastSuccessAt)
        withContext(Dispatchers.Default) { delay(100) }
        assertEquals(emptyList(), volume.backups())

        clock.now = afterNightly
        val s = awaitStatus("backup success") { it.backup.lastSuccessAt != null }

        assertEquals(afterNightly, s.backup.lastSuccessAt)
        assertNull(s.backup.lastError)
        assertEquals(listOf("kontor-backup-2026-03-14.db"), volume.backups())
    }

    @Test
    fun backupRestoresByReplacingTheDatabaseFile() {
        val restored = Files.createTempFile("kontor-restored", ".db")
        try {
            volumeTest(beforeNightly) { volume ->
                addCash("Bäckerei Schmidt")
                clock.now = afterNightly
                awaitStatus("backup success") { it.backup.lastSuccessAt != null }
                volume.resolve("kontor-backup-2026-03-14.db").copyTo(restored, overwrite = true)
            }
            runServer(restored) {
                assertEquals(
                    listOf("Bäckerei Schmidt"),
                    client.get("/api/transactions").body<List<TransactionDto>>().map { it.merchant },
                )
            }
        } finally {
            Files.deleteIfExists(restored)
        }
    }

    @Test
    fun onlyTheLastSevenBackupsAreKept() = volumeTest(beforeNightly) { volume ->
        addCash("Bäckerei Schmidt")
        for (day in 14..22) {
            val at = Instant.parse("2026-03-${day}T04:00:00Z")
            clock.now = at
            awaitStatus("backup of day $day") { it.backup.lastSuccessAt == at }
        }
        assertEquals((16..22).map { "kontor-backup-2026-03-$it.db" }, volume.backups())
    }

    @Test
    fun backupRunsOnlyOncePerNight() = volumeTest(afterNightly) { volume ->
        val first = awaitStatus("first backup") { it.backup.lastSuccessAt != null }
        clock.now = afterNightly + 2.hours
        withContext(Dispatchers.Default) { delay(100) }
        assertEquals(first, status())
        assertEquals(1, volume.backups().size)
    }

    @Test
    fun failedBackupIsVisibleInStatusAndClearedByNextSuccess() {
        val volume = Files.createTempDirectory("kontor-volume")
        try {
            val missing = volume.resolve("not-mounted")
            val db = volume.resolve("kontor.db")
            val config = BackupConfig(db.toString(), missing, pollInterval = 5.milliseconds)
            runServer(db, TestClock(afterNightly), config) {
                val failed = awaitStatus("backup failure") { it.backup.lastError != null }
                assertNull(failed.backup.lastSuccessAt)
                assertEquals(afterNightly, failed.backup.lastErrorAt)
                assertTrue(failed.backup.lastError!!.isNotBlank())

                Files.createDirectory(missing)
                clock.now = afterNightly + 2.hours
                val ok = awaitStatus("backup success") { it.backup.lastSuccessAt != null }
                assertNull(ok.backup.lastError)
                assertNotNull(ok.backup.lastSuccessAt)
                assertEquals(1, missing.backups().size)
            }
        } finally {
            volume.deleteRecursively()
        }
    }

    @Test
    fun statusAfterRestartStillShowsTheLastBackup() {
        val volume = Files.createTempDirectory("kontor-volume")
        try {
            val db = volume.resolve("kontor.db")
            val config = BackupConfig(db.toString(), volume, pollInterval = 5.milliseconds)
            runServer(db, TestClock(afterNightly), config) {
                awaitStatus("backup success") { it.backup.lastSuccessAt != null }
            }
            runServer(db, TestClock(afterNightly + 1.hours), config) {
                withContext(Dispatchers.Default) { delay(100) }
                assertNotNull(status().backup.lastSuccessAt)
                assertEquals(1, volume.backups().size)
            }
        } finally {
            volume.deleteRecursively()
        }
    }

    @Test
    fun statusWithoutBackupConfiguredReportsNothing() = kontorTest {
        assertEquals(StatusDto(BackupStatusDto()), status())
    }
}
