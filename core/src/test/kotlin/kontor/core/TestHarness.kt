package kontor.core

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Instant

/** A clock the test moves by hand. */
class TestClock(var now: Instant) : Clock {
    override fun now(): Instant = now
}

class TestKontor(
    val service: KontorService,
    val clock: TestClock,
    val mailbox: FakeMailbox,
    val dbFile: Path,
)

/** Runs [block] against a [KontorService] backed by [dbFile], initializing/upgrading the schema first. */
fun runKontor(
    dbFile: Path,
    clock: TestClock = TestClock(Instant.parse("2026-03-14T09:30:00Z")),
    mailbox: FakeMailbox? = FakeMailbox(),
    bankDomain: String = DEFAULT_BANK_DOMAIN,
    block: suspend TestKontor.() -> Unit,
) {
    JdbcSqlDatabase(dbFile).use { db ->
        initializeSchema(db, clock)
        val effectiveMailbox = mailbox ?: FakeMailbox()
        val service = KontorService(db, clock, mailbox = mailbox, bankDomain = bankDomain)
        runBlocking { TestKontor(service, clock, effectiveMailbox, dbFile).block() }
    }
}

/** [runKontor] on a fresh temporary SQLite database. */
fun kontorTest(
    clock: TestClock = TestClock(Instant.parse("2026-03-14T09:30:00Z")),
    withMailbox: Boolean = true,
    bankDomain: String = DEFAULT_BANK_DOMAIN,
    block: suspend TestKontor.() -> Unit,
) {
    val dbFile = Files.createTempFile("kontor-test", ".db")
    try {
        runKontor(dbFile, clock, mailbox = if (withMailbox) FakeMailbox() else null, bankDomain = bankDomain, block = block)
    } finally {
        Files.deleteIfExists(dbFile)
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.fileName.toString() + "-wal"))
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.fileName.toString() + "-shm"))
    }
}

fun assertKontorError(expected: KontorErrorKind, expectedCode: String? = null, block: () -> Unit): KontorException {
    val ex = assertFailsWith<KontorException> { block() }
    assertEquals(expected, ex.kind, ex.message)
    if (expectedCode != null) assertEquals(expectedCode, ex.code, ex.message)
    return ex
}
