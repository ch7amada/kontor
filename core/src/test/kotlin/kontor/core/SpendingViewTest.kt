package kontor.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpendingViewTest {
    @Test
    fun monthLabelsAreGerman() {
        assertEquals("Oktober 2026", germanMonthLabel(YearMonth(2026, 10)))
        assertEquals("Januar 2027", germanMonthLabel(YearMonth(2027, 1)))
        assertEquals("März 2026", germanMonthLabel(YearMonth(2026, 3)))
        assertEquals("Dezember 2025", germanMonthLabel(YearMonth(2025, 12)))
    }

    @Test
    fun allTwelveMonthNamesExist() {
        assertEquals(12, (1..12).map { germanMonthLabel(YearMonth(2026, it)).substringBefore(' ') }.toSet().size)
    }

    @Test
    fun monthSwitchingCrossesYearBoundaries() {
        assertEquals(YearMonth(2025, 12), previousMonth(YearMonth(2026, 1)))
        assertEquals(YearMonth(2027, 1), nextMonth(YearMonth(2026, 12)))
        assertEquals(YearMonth(2026, 9), previousMonth(YearMonth(2026, 10)))
    }

    @Test
    fun nextIsOnlyOfferedBeforeTheCurrentMonth() {
        val current = YearMonth(2026, 10)
        assertTrue(canGoToNextMonth(YearMonth(2026, 9), current))
        assertFalse(canGoToNextMonth(current, current))
        assertFalse(canGoToNextMonth(YearMonth(2026, 11), current))
    }

    private fun c(name: String, netCents: Long) = CategorySpending(name = name, netCents = netCents)

    @Test
    fun barLengthsAreProportionalToTheLargestCategoryByMagnitude() {
        assertEquals(listOf(1f, 0.5f, 0.25f), barFractions(listOf(c("a", 400), c("b", -200), c("c", 100))))
    }

    @Test
    fun noCategoriesMeansNoBars() {
        assertEquals(emptyList(), barFractions(emptyList()))
    }

    @Test
    fun sharesAreWholePercentsOfTheTotal() {
        assertEquals(33, sharePercent(1, 3))
        assertEquals(67, sharePercent(2, 3))
        assertEquals(100, sharePercent(5, 5))
        assertEquals(0, sharePercent(0, 0))
    }

    @Test
    fun theReviewLineHandlesNoneOneAndMany() {
        assertEquals("Keine E-Mails warten in Prüfen", reviewWaitingLabel(0))
        assertEquals("1 E-Mail wartet in Prüfen", reviewWaitingLabel(1))
        assertEquals("3 E-Mails warten in Prüfen", reviewWaitingLabel(3))
    }

    @Test
    fun aCategorysAccessibleDescriptionNamesSignedAmountAndSideShare() {
        assertEquals(
            "Lebensmittel: -123,45 €, 25 % der Ausgaben",
            describeCategorySpending(c("Lebensmittel", -12_345), incomeCents = 245_000, expenseCents = 49_380),
        )
        assertEquals(
            "Einkommen: +2.450,00 €, 100 % der Einnahmen",
            describeCategorySpending(c("Einkommen", 245_000), incomeCents = 245_000, expenseCents = 49_380),
        )
    }

    @Test
    fun dateRangeLabelsAndDurationsAreGerman() {
        assertEquals("15.09.2026 – 14.10.2026", germanDateRangeLabel(LocalDate(2026, 9, 15), LocalDate(2026, 10, 14)))
        assertEquals("15.09.2026", germanDateRangeLabel(LocalDate(2026, 9, 15), LocalDate(2026, 9, 15)))
        assertEquals("1 Tag", germanDurationLabel(LocalDate(2026, 9, 15), LocalDate(2026, 9, 15)))
        assertEquals("30 Tage", germanDurationLabel(LocalDate(2026, 9, 15), LocalDate(2026, 10, 14)))
        assertEquals("Keine Umsätze in diesem Monat.", spendingEmptyLabel(SpendingPeriod.Month(YearMonth(2026, 10))))
        assertEquals(
            "Keine Umsätze in diesem Zeitraum.",
            spendingEmptyLabel(SpendingPeriod.CustomRange(LocalDate(2026, 9, 15), LocalDate(2026, 10, 14))),
        )
    }

    @Test
    fun dateRangeFormValidatesGermanIsoOrderAndMissingFields() {
        assertEquals(
            DateRangeFormCheck.Valid(LocalDate(2026, 9, 15), LocalDate(2026, 10, 14)),
            checkDateRangeForm("15.09.2026", "2026-10-14"),
        )
        assertEquals(
            DateRangeFormCheck.Valid(LocalDate(2026, 10, 1), LocalDate(2026, 10, 1)),
            checkDateRangeForm("01.10.2026", "01.10.2026"),
        )

        val missing = checkDateRangeForm("", " ") as DateRangeFormCheck.Invalid
        assertEquals(listOf(DateRangeFormField.FROM, DateRangeFormField.TO), missing.problems.map { it.field })

        val badFormat = checkDateRangeForm("32.10.2026", "14.10.2026") as DateRangeFormCheck.Invalid
        assertEquals(listOf(DateRangeFormField.FROM), badFormat.problems.map { it.field })

        val inverted = checkDateRangeForm("15.10.2026", "14.10.2026") as DateRangeFormCheck.Invalid
        assertEquals(listOf(DateRangeFormField.TO), inverted.problems.map { it.field })
    }
}
