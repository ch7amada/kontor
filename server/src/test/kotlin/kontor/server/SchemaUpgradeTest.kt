package kontor.server

import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kontor.shared.AccountDto
import kontor.shared.CategoryDto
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
                val giro = client.get("/api/accounts").body<List<AccountDto>>().single { it.name == "Giro" }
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
}
