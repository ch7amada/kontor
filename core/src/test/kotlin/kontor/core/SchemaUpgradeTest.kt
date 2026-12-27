package kontor.core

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

            runKontor(file) {
                assertEquals(9, service.categories().size)
                assertEquals(null, service.transactions().single().categoryId)
                assertEquals(false, service.transactions().single().categoryException)
                val accounts = service.accounts()
                assertEquals(listOf("Giro" to AccountKind.GIRO, "Bargeld" to AccountKind.CASH), accounts.map { it.name to it.kind })
                val giro = accounts.single { it.kind == AccountKind.GIRO }
                service.createImportRule(ImportRuleRequest(SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)))
                mailbox.add("netto-single", Instant.parse("2026-03-13T09:15:00Z"), labels = setOf("Sparkasse"))

                assertEquals(PullResult(newEmails = 1, transactions = 1), service.pull())
                assertEquals(setOf("Alt", "Markt Beispiel"), service.transactions().map { it.merchant }.toSet())
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun theBookedSumOfExistingBalancesIsBackfilledFromTheirTransactions() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runKontor(file) {
                val giro = service.accounts().single { it.name == "Giro" }
                service.createImportRule(ImportRuleRequest(SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)))
                mailbox.add("saldo-1", Instant.parse("2026-03-10T09:00:00Z"), labels = setOf("Sparkasse"))
                mailbox.add("saldo-3", Instant.parse("2026-03-12T09:00:00Z"), labels = setOf("Sparkasse"))
                service.pull()
            }
            DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
                c.createStatement().use { it.execute("ALTER TABLE balance_snapshot DROP COLUMN booked_cents") }
            }

            runKontor(file) {
                val imported = service.transactions().single { it.amountCents == -500L }
                service.deleteTransaction(imported.id)
                mailbox.add("saldo-2", Instant.parse("2026-03-11T09:00:00Z"), labels = setOf("Sparkasse"))
                service.pull()

                assertEquals(emptyList(), service.gaps())
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun existingFalseOpenGapsFromOutOfOrderEmailsAreClearedOnStartup() {
        val file = Files.createTempFile("kontor-test", ".db")
        try {
            runKontor(file) {
                val giro = service.accounts().single { it.name == "Giro" }
                service.createImportRule(ImportRuleRequest(SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)))
                mailbox.add("saldo-1", Instant.parse("2026-03-10T09:00:00Z"), labels = setOf("Sparkasse"))
                mailbox.add("saldo-3", Instant.parse("2026-03-11T09:00:00Z"), labels = setOf("Sparkasse"))
                mailbox.add("saldo-2", Instant.parse("2026-03-12T09:00:00Z"), labels = setOf("Sparkasse"))
                service.pull()
            }
            DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
                c.createStatement().use {
                    it.execute(
                        "INSERT INTO gap (account_id, from_date, to_date, missing_cents, state, email_id, created_at) " +
                            "SELECT account_id, '2026-03-10', '2026-03-11', -1000, 'OPEN', email_id, '2026-03-11T09:00:00Z' " +
                            "FROM balance_snapshot WHERE cents = 48500",
                    )
                }
            }

            runKontor(file) {
                assertEquals(emptyList(), service.gaps())
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
