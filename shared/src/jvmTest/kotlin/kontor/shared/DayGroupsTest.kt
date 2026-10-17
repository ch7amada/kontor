package kontor.shared

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class DayGroupsTest {
    private fun tx(id: Long, date: String) = TransactionDto(
        id = id, accountId = 1, date = LocalDate.parse(date), amountCents = -100, direction = Direction.OUT,
        merchant = "M$id", origin = Origin.MANUAL, createdAt = Instant.fromEpochSeconds(0),
    )

    @Test
    fun groupsTransactionsByDayNewestFirstKeepingOrderWithinTheDay() {
        val groups = groupByDay(listOf(tx(1, "2026-10-15"), tx(2, "2026-10-17"), tx(3, "2026-10-15"), tx(4, "2026-10-17")))

        assertEquals(listOf(LocalDate.parse("2026-10-17"), LocalDate.parse("2026-10-15")), groups.map { it.date })
        assertEquals(listOf(listOf(2L, 4L), listOf(1L, 3L)), groups.map { g -> g.transactions.map { it.id } })
    }

    @Test
    fun noTransactionsMeansNoGroups() {
        assertEquals(emptyList(), groupByDay(emptyList()))
    }

    private val today = LocalDate.parse("2026-10-17")

    @Test
    fun labelsTodayAndYesterdayInGerman() {
        assertEquals("Heute", formatDayLabel(today, today))
        assertEquals("Gestern", formatDayLabel(LocalDate.parse("2026-10-16"), today))
    }

    @Test
    fun labelsOtherDaysWithWeekdayAndMonthName() {
        assertEquals("Mittwoch, 14. Oktober", formatDayLabel(LocalDate.parse("2026-10-14"), today))
        assertEquals("Donnerstag, 1. Januar", formatDayLabel(LocalDate.parse("2026-01-01"), today))
        assertEquals("Donnerstag, 12. März", formatDayLabel(LocalDate.parse("2026-03-12"), today))
    }

    @Test
    fun otherYearsShowTheYear() {
        assertEquals("Mittwoch, 31. Dezember 2025", formatDayLabel(LocalDate.parse("2025-12-31"), today))
    }
}
