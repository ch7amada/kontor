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
    embeddedServer(Netty, port = port, host = host) { kontorModule(db, backup = BackupConfig(dbPath)) }.start(wait = true)
}
