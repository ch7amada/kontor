package kontor.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OriginalAmountTest {
    @Test
    fun formatsInTheCurrencysMinorUnits() {
        assertEquals("15,00 USD", formatOriginalAmount(OriginalAmountDto(1_500, "USD")))
        assertEquals("1.500 JPY", formatOriginalAmount(OriginalAmountDto(1_500, "JPY")))
        assertEquals("1,250 KWD", formatOriginalAmount(OriginalAmountDto(1_250, "KWD")))
        assertEquals("0,05 GBP", formatOriginalAmount(OriginalAmountDto(5, "GBP")))
    }

    @Test
    fun parsesGermanAmountsIntoMinorUnits() {
        assertEquals(1_250L, parseMinorUnits("12,5", "USD"))
        assertEquals(150_000L, parseMinorUnits("1.500,00", "CHF"))
        assertEquals(1_500L, parseMinorUnits("1.500", "JPY"))
        assertNull(parseMinorUnits("15,5", "JPY"))
        assertEquals(1_250L, parseMinorUnits("1,25", "KWD"))
        assertNull(parseMinorUnits("1,2345", "KWD"))
        assertNull(parseMinorUnits("abc", "USD"))
        assertNull(parseMinorUnits("", "JPY"))
    }

    @Test
    fun aValidOriginalAmountHasAForeignIsoCodeAndAPositiveAmount() {
        assertNull(originalAmountProblem(OriginalAmountDto(1, "USD")))
        assertNotNull(originalAmountProblem(OriginalAmountDto(1, "usd")))
        assertNotNull(originalAmountProblem(OriginalAmountDto(1, "US")))
        assertNotNull(originalAmountProblem(OriginalAmountDto(1, "EUR")))
        assertNotNull(originalAmountProblem(OriginalAmountDto(0, "USD")))
    }
}
