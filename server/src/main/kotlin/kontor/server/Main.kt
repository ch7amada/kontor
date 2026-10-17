package kontor.server

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty

/**
 * Configuration comes from the environment:
 * KONTOR_DB (database file), KONTOR_HOST (bind address), KONTOR_PORT.
 * Without a deliberate KONTOR_HOST the server binds to loopback only (ADR-0001).
 */
fun main() {
    val dbPath = System.getenv("KONTOR_DB") ?: "kontor.db"
    val db = openDatabase(dbPath)
    val host = System.getenv("KONTOR_HOST") ?: "127.0.0.1"
    val port = System.getenv("KONTOR_PORT")?.toInt() ?: 8080
    // Ticket #5 plugs the IMAP Mailbox adapter in here; until then Pulls answer 503 and nothing is scheduled.
    val mailbox: Mailbox? = null
    embeddedServer(Netty, port = port, host = host) {
        kontorModule(db, backup = BackupConfig(dbPath), mailbox = mailbox, pullSchedule = PullSchedule())
    }.start(wait = true)
}
