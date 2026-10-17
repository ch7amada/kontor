package kontor.shared

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GermanDatesTest {
    @Test
    fun formatsDayMonthYear() {
        assertEquals("01.03.2026", formatGermanDate(LocalDate(2026, 3, 1)))
        assertEquals("31.12.2025", formatGermanDate(LocalDate(2025, 12, 31)))
    }

    @Test
    fun parsesGermanAndIsoDates() {
        assertEquals(LocalDate(2026, 3, 1), parseGermanOrIsoDate("01.03.2026"))
        assertEquals(LocalDate(2026, 3, 1), parseGermanOrIsoDate(" 1.3.2026 "))
        assertEquals(LocalDate(2026, 3, 1), parseGermanOrIsoDate("2026-03-01"))
    }

    @Test
    fun monthKeyAndLabel() {
        assertEquals("2026-03", monthKey(LocalDate(2026, 3, 31)))
        assertEquals("2025-12", monthKey(LocalDate(2025, 12, 1)))
        assertEquals("März 2026", formatMonthLabel("2026-03"))
        assertEquals("Dezember 2025", formatMonthLabel("2025-12"))
        assertEquals("kaputt", formatMonthLabel("kaputt"))
    }

    @Test
    fun rejectsInvalidDates() {
        assertNull(parseGermanOrIsoDate(""))
        assertNull(parseGermanOrIsoDate("31.02.2026"))
        assertNull(parseGermanOrIsoDate("morgen"))
        assertNull(parseGermanOrIsoDate("2026-13-01"))
    }
}
