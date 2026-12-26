package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.AccountKind
import kontor.shared.CategoryDto
import kontor.shared.GapDto
import kontor.shared.ImportRuleRequest
import kontor.shared.PullResultDto
import kontor.shared.SelectorType
import kontor.shared.TransactionDto
import kotlinx.datetime.LocalDate
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class SchemaUpgradeTest {
    /** A database as the skeleton release (before Import Rules) left it must keep working with its data. */
    @Test
    fun aDatabaseFromBeforeImportRulesIsUpgradedInPlace() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
                c.createStatement().use {
                    it.execute("CREATE TABLE account (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE)")
                    it.execute(
                        "CREATE TABLE transaction_ (id INTEGER PRIMARY KEY AUTOINCREMENT, account_id BIGINT NOT NULL, " +
                            "date TEXT NOT NULL, amount_cents BIGINT NOT NULL, merchant TEXT NOT NULL, note TEXT NULL, " +
                            "origin TEXT NOT NULL, created_at TEXT NOT NULL, FOREIGN KEY (account_id) REFERENCES account(id))",
                    )
                    it.execute("INSERT INTO account (name) VALUES ('Giro'), ('Bargeld')")
                    it.execute(
                        "INSERT INTO transaction_ (account_id, date, amount_cents, merchant, origin, created_at) " +
                            "VALUES (2, '2026-03-01', -500, 'Alt', 'MANUAL', '2026-03-01T10:00:00Z')",
                    )
                }
            }

            runServer(file) {
                // Categories arrive with the upgrade: seeded defaults, and the old Transaction is uncategorized.
                assertEquals(9, client.get("/api/categories").body<List<CategoryDto>>().size)
                assertEquals(null, client.get("/api/transactions").body<List<TransactionDto>>().single().categoryId)
                // The seeded Accounts of the old layout get their kind.
                val accounts = client.get("/api/accounts").body<List<AccountDto>>()
                assertEquals(listOf("Giro" to AccountKind.GIRO, "Bargeld" to AccountKind.CASH), accounts.map { it.name to it.kind })
                val giro = accounts.single { it.kind == AccountKind.GIRO }
                client.post("/api/import-rules") {
                    contentType(ContentType.Application.Json)
                    setBody(ImportRuleRequest(SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)))
                }
                mailbox.add("netto-single", Instant.parse("2026-03-13T09:15:00Z"), labels = setOf("Sparkasse"))

                assertEquals(PullResultDto(newEmails = 1, transactions = 1), client.post("/api/pull").body())
                assertEquals(setOf("Alt", "Markt Beispiel"), client.get("/api/transactions").body<List<TransactionDto>>().map { it.merchant }.toSet())
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /**
     * A database from before the Balance snapshot kept its email's booked sum: the sum is backfilled from the Transactions
     * at upgrade, so deleting one of them afterwards does not change what that email is checked against.
     */
    @Test
    fun theBookedSumOfExistingBalancesIsBackfilledFromTheirTransactions() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runServer(file) {
                val giro = client.get("/api/accounts").body<List<AccountDto>>().single { it.name == "Giro" }
                client.post("/api/import-rules") {
                    contentType(ContentType.Application.Json)
                    setBody(ImportRuleRequest(SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)))
                }
                mailbox.add("saldo-1", Instant.parse("2026-03-10T09:00:00Z"), labels = setOf("Sparkasse"))
                mailbox.add("saldo-3", Instant.parse("2026-03-12T09:00:00Z"), labels = setOf("Sparkasse"))
                client.post("/api/pull")
            }
            // The layout of the earlier release: no booked sum on the snapshot.
            DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
                c.createStatement().use { it.execute("ALTER TABLE balance_snapshot DROP COLUMN booked_cents") }
            }

            runServer(file) {
                val imported = client.get("/api/transactions").body<List<TransactionDto>>().single { it.amountCents == -500L }
                client.delete("/api/transactions/${imported.id}")
                mailbox.add("saldo-2", Instant.parse("2026-03-11T09:00:00Z"), labels = setOf("Sparkasse"))
                client.post("/api/pull")

                // saldo-3 is now checked against saldo-2 (490,00) with its own -5,00 as the bank reported it: no Gap.
                assertEquals(emptyList(), client.get("/api/gaps").body<List<GapDto>>())
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /**
     * A database that already contains out-of-order Balance snapshots with false open Gaps from an earlier version
     * has those false Gaps reconciled away when opened.
     */
    @Test
    fun existingFalseOpenGapsFromOutOfOrderEmailsAreClearedOnStartup() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runServer(file) {
                val giro = client.get("/api/accounts").body<List<AccountDto>>().single { it.name == "Giro" }
                client.post("/api/import-rules") {
                    contentType(ContentType.Application.Json)
                    setBody(ImportRuleRequest(SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)))
                }
                mailbox.add("saldo-1", Instant.parse("2026-03-10T09:00:00Z"), labels = setOf("Sparkasse"))
                mailbox.add("saldo-3", Instant.parse("2026-03-11T09:00:00Z"), labels = setOf("Sparkasse"))
                mailbox.add("saldo-2", Instant.parse("2026-03-12T09:00:00Z"), labels = setOf("Sparkasse"))
                client.post("/api/pull")
            }
            // Simulate the stale OPEN Gap an older server left behind when saldo-2 arrived with a later receivedAt.
            DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
                c.createStatement().use {
                    it.execute(
                        "INSERT INTO gap (account_id, from_date, to_date, missing_cents, state, email_id, created_at) " +
                            "SELECT account_id, '2026-03-10', '2026-03-11', -1000, 'OPEN', email_id, '2026-03-11T09:00:00Z' " +
                            "FROM balance_snapshot WHERE cents = 48500",
                    )
                }
            }

            runServer(file) {
                assertEquals(emptyList(), client.get("/api/gaps").body<List<GapDto>>())
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
