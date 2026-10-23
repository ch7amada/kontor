package kontor.server

import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** A clock the test moves by hand. */
class TestClock(var now: Instant) : Clock {
    override fun now(): Instant = now
}

class TestKontor(val client: HttpClient, val clock: TestClock, val mailbox: FakeMailbox, val suggester: FakeSuggester)

/**
 * Runs the real Ktor application in-process on [dbFile], with a controllable clock and a fake Mailbox.
 * Without [withSuggester] the server runs with no Category Suggester at all ([suggester] is then never called).
 */
fun runServer(
    dbFile: Path,
    clock: TestClock = TestClock(Instant.parse("2026-03-14T09:30:00Z")),
    backup: BackupConfig? = null,
    mailbox: FakeMailbox = FakeMailbox(),
    pullSchedule: PullSchedule? = null,
    suggester: FakeSuggester = FakeSuggester(),
    withSuggester: Boolean = true,
    bankDomain: String = DEFAULT_BANK_DOMAIN,
    block: suspend TestKontor.() -> Unit,
) = testApplication {
    application {
        kontorModule(
            openDatabase(dbFile.toString()), clock, backup, mailbox, pullSchedule,
            suggester = suggester.takeIf { withSuggester }, suggestionSchedule = SuggestionSchedule(pollInterval = 5.milliseconds), bankDomain = bankDomain,
        )
    }
    val client = createClient { install(ContentNegotiation) { json() } }
    TestKontor(client, clock, mailbox, suggester).block()
}

/** [runServer] on a fresh temporary SQLite database. */
fun kontorTest(
    clock: TestClock = TestClock(Instant.parse("2026-03-14T09:30:00Z")),
    pullSchedule: PullSchedule? = null,
    bankDomain: String = DEFAULT_BANK_DOMAIN,
    block: suspend TestKontor.() -> Unit,
) {
    val dbFile = Files.createTempFile("kontor-test", ".db")
    try {
        runServer(dbFile, clock, pullSchedule = pullSchedule, bankDomain = bankDomain, block = block)
    } finally {
        Files.deleteIfExists(dbFile)
    }
}
