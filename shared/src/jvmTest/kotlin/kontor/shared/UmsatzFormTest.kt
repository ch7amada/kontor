package kontor.shared

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class UmsatzFormTest {
    @Test
    fun aCompleteFormGivesTrimmedFieldsInCents() {
        assertEquals(
            UmsatzFormCheck.Valid(UmsatzFields(LocalDate(2026, 3, 12), "Bäckerei", 1_250)),
            checkUmsatzForm(date = "12.03.2026", merchant = "  Bäckerei ", amount = "12,50"),
        )
    }

    @Test
    fun germanAndIsoDatesAreBothAccepted() {
        assertEquals(
            UmsatzFormCheck.Valid(UmsatzFields(LocalDate(2026, 3, 12), "Bäckerei", null)),
            checkUmsatzForm(date = "2026-03-12", merchant = "Bäckerei"),
        )
    }

    @Test
    fun aFormWithoutAmountFieldSkipsTheAmountCheck() {
        assertEquals(LocalDate(2026, 3, 1), (checkUmsatzForm("1.3.2026", "Fehlender Umsatz") as UmsatzFormCheck.Valid).fields.date)
    }

    @Test
    fun anOriginalAmountIsOptionalAndParsedInItsCurrencysMinorUnits() {
        val plain = checkUmsatzForm("12.03.2026", "Diner", amount = "13,80") as UmsatzFormCheck.Valid
        assertEquals(null, plain.fields.originalAmount)

        val dollars = checkUmsatzForm("12.03.2026", "Diner", amount = "13,80", originalAmount = "15", originalCurrency = " usd ") as UmsatzFormCheck.Valid
        assertEquals(OriginalAmountDto(1_500, "USD"), dollars.fields.originalAmount)

        val yen = checkUmsatzForm("12.03.2026", "Ramen", amount = "60", originalAmount = "1.000", originalCurrency = "JPY") as UmsatzFormCheck.Valid
        assertEquals(OriginalAmountDto(1_000, "JPY"), yen.fields.originalAmount)
    }

    @Test
    fun anIncompleteOrInvalidOriginalAmountIsReported() {
        assertEquals(
            invalid(UmsatzFormField.ORIGINAL_CURRENCY, "Originalbetrag und Währung bitte zusammen angeben."),
            checkUmsatzForm("12.03.2026", "Diner", amount = "1", originalAmount = "15"),
        )
        assertEquals(
            invalid(UmsatzFormField.ORIGINAL_AMOUNT, "Originalbetrag und Währung bitte zusammen angeben."),
            checkUmsatzForm("12.03.2026", "Diner", amount = "1", originalCurrency = "USD"),
        )
        assertEquals(
            invalid(UmsatzFormField.ORIGINAL_AMOUNT, "Originalbetrag bitte als Zahl eingeben, z. B. 12,50."),
            checkUmsatzForm("12.03.2026", "Diner", amount = "1", originalAmount = "15,5", originalCurrency = "JPY"),
        )
        assertEquals(
            invalid(UmsatzFormField.ORIGINAL_CURRENCY, originalAmountProblem(OriginalAmountDto(1, "EUR"))!!),
            checkUmsatzForm("12.03.2026", "Diner", amount = "1", originalAmount = "1", originalCurrency = "eur"),
        )
        assertEquals(
            invalid(UmsatzFormField.ORIGINAL_CURRENCY, originalAmountProblem(OriginalAmountDto(1, "DOLLAR"))!!),
            checkUmsatzForm("12.03.2026", "Diner", amount = "1", originalAmount = "1", originalCurrency = "Dollar"),
        )
    }

    @Test
    fun everyFieldReportsItsOwnProblemInFieldOrder() {
        assertEquals(
            UmsatzFormCheck.Invalid(
                listOf(
                    UmsatzFormProblem(UmsatzFormField.AMOUNT, "Betrag bitte als Zahl eingeben, z. B. 12,50."),
                    UmsatzFormProblem(UmsatzFormField.MERCHANT, "Händler fehlt."),
                    UmsatzFormProblem(UmsatzFormField.DATE, "Datum bitte als TT.MM.JJJJ eingeben."),
                ),
            ),
            checkUmsatzForm("kein Datum", "", amount = "0"),
        )
        assertEquals(invalid(UmsatzFormField.AMOUNT, "Betrag bitte als Zahl eingeben, z. B. 12,50."), checkUmsatzForm("12.03.2026", "Bäckerei", amount = "zwölf"))
        assertEquals(invalid(UmsatzFormField.MERCHANT, "Händler fehlt."), checkUmsatzForm("12.03.2026", " ", amount = "1"))
        assertEquals(invalid(UmsatzFormField.DATE, "Datum bitte als TT.MM.JJJJ eingeben."), checkUmsatzForm("31.02.2026", "Bäckerei", amount = "1"))
    }

    @Test
    fun emptyRequiredFieldsAreMissingNotMalformed() {
        assertEquals(
            UmsatzFormCheck.Invalid(
                listOf(
                    UmsatzFormProblem(UmsatzFormField.AMOUNT, "Betrag fehlt."),
                    UmsatzFormProblem(UmsatzFormField.MERCHANT, "Händler fehlt."),
                    UmsatzFormProblem(UmsatzFormField.DATE, "Datum fehlt."),
                ),
            ),
            checkUmsatzForm(" ", "", amount = ""),
        )
        // A form without an amount field (Lücke) never reports one.
        assertEquals(invalid(UmsatzFormField.MERCHANT, "Händler fehlt."), checkUmsatzForm("12.03.2026", ""))
    }

    private fun invalid(field: UmsatzFormField, message: String) = UmsatzFormCheck.Invalid(listOf(UmsatzFormProblem(field, message)))
}
