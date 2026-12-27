package kontor.core

import kotlinx.datetime.LocalDate
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseBackupTest {
    @Test
    fun exportWritesAConsistentStandaloneSnapshotThatRestoresAllData() = kontorTest {
        val bargeld = service.accounts().single { it.kind == AccountKind.CASH }
        val food = service.categories().single { it.name == "Lebensmittel" }
        val tx = service.createTransaction(CreateTransactionRequest(bargeld.id, LocalDate(2026, 3, 12), 1250, Direction.OUT, "Bäckerei"))
        service.updateTransaction(tx.id, UpdateTransactionRequest(categoryId = food.id, note = "Brötchen"))
        service.saveOverviewRange(LocalDate(2026, 3, 1), LocalDate(2026, 3, 20))

        val export = Files.createTempFile("kontor-export", ".db")
        try {
            service.exportDatabase(export)
            runKontor(export) {
                val restored = service.transactions().single()
                assertEquals("Bäckerei", restored.merchant)
                assertEquals(-1250L, restored.amountCents)
                assertEquals(food.id, restored.categoryId)
                assertEquals("Brötchen", restored.note)
                assertEquals(listOf(MerchantCategory("Bäckerei", food.id)), service.merchantCategories())
                assertEquals(SpendingPeriod.CustomRange(LocalDate(2026, 3, 1), LocalDate(2026, 3, 20)), service.savedOverviewRange())
            }
        } finally {
            Files.deleteIfExists(export)
        }
    }

    @Test
    fun validateRejectsUnrelatedOrCorruptFiles() {
        val emptySqlite = Files.createTempFile("kontor-other", ".db")
        val junk = Files.createTempFile("kontor-junk", ".db")
        try {
            DriverManager.getConnection("jdbc:sqlite:$emptySqlite").use { c ->
                c.createStatement().use { it.execute("CREATE TABLE other (id INTEGER PRIMARY KEY)") }
            }
            Files.writeString(junk, "not a sqlite file at all")

            assertKontorError(KontorErrorKind.BAD_REQUEST) {
                validateKontorDatabaseFile(emptySqlite, ::JdbcSqlDatabase)
            }
            assertKontorError(KontorErrorKind.BAD_REQUEST) {
                validateKontorDatabaseFile(junk, ::JdbcSqlDatabase)
            }
        } finally {
            Files.deleteIfExists(emptySqlite)
            Files.deleteIfExists(junk)
        }
    }
}
