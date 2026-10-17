package kontor.server

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty

/**
 * Configuration comes from the environment:
 * KONTOR_DB (database file), KONTOR_HOST (bind address), KONTOR_PORT, and the Mailbox credentials
 * KONTOR_MAILBOX_USER / KONTOR_MAILBOX_PASSWORD (a Gmail app password; see [ImapConfig.fromEnv]),
 * and the Category Suggester KONTOR_OLLAMA_URL / KONTOR_OLLAMA_MODEL (see [OllamaCategorySuggester]).
 * Without a deliberate KONTOR_HOST the server binds to loopback only (ADR-0001).
 */
fun main() {
    val dbPath = System.getenv("KONTOR_DB") ?: "kontor.db"
    val db = openDatabase(dbPath)
    val host = System.getenv("KONTOR_HOST") ?: "127.0.0.1"
    val port = System.getenv("KONTOR_PORT")?.toInt() ?: 8080
    // Without credentials there is no Mailbox: nothing is scheduled and Pulls answer 503.
    val mailbox: Mailbox? = ImapConfig.fromEnv()?.let { ImapMailbox(it) }
    // Without KONTOR_OLLAMA_URL there is no Category Suggester: imported Transactions of new Merchants stay uncategorized.
    val suggester: CategorySuggester? = System.getenv("KONTOR_OLLAMA_URL")?.takeIf { it.isNotBlank() }?.let { url ->
        OllamaCategorySuggester(url, model = System.getenv("KONTOR_OLLAMA_MODEL")?.takeIf { it.isNotBlank() } ?: DEFAULT_OLLAMA_MODEL)
    }
    embeddedServer(Netty, port = port, host = host) {
        kontorModule(db, backup = BackupConfig(dbPath), mailbox = mailbox, pullSchedule = PullSchedule(), suggester = suggester)
    }.start(wait = true)
}
