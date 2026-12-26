package kontor.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MoneyTest {
    @Test
    fun formatsCentsInGermanNotation() {
        assertEquals("0,00 €", formatEuro(0))
        assertEquals("0,05 €", formatEuro(5))
        assertEquals("12,50 €", formatEuro(1250))
        assertEquals("1.234,56 €", formatEuro(123456))
        assertEquals("-1.234,56 €", formatEuro(-123456))
        assertEquals("-0,07 €", formatEuro(-7))
        assertEquals("1.000.000,00 €", formatEuro(100_000_000))
        assertEquals("-92.233.720.368.547.758,08 €", formatEuro(Long.MIN_VALUE))
        assertEquals("+12,50 €", formatSignedEuro(1250))
        assertEquals("-12,50 €", formatSignedEuro(-1250))
        assertEquals("0,00 €", formatSignedEuro(0))
    }

    @Test
    fun parsesGermanAmountsToExactCents() {
        assertEquals(1250L, parseEuroCents("12,50"))
        assertEquals(1250L, parseEuroCents(" 12,5 "))
        assertEquals(1200L, parseEuroCents("12"))
        assertEquals(123456L, parseEuroCents("1.234,56"))
        assertEquals(7L, parseEuroCents("0,07"))
        assertEquals(7L, parseEuroCents(",07"))
    }

    @Test
    fun rejectsAnythingThatIsNotAPositiveAmountWithAtMostTwoDecimals() {
        for (bad in listOf("", " ", "abc", "12,345", "12,", "-5,00", "1,2,3", "12.50.1", "12.50", "1.23", "1e3", "9999999999999999999,00")) {
            assertNull(parseEuroCents(bad), "should reject '$bad'")
        }
    }
}
