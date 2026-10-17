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
    fun theFirstProblemInFieldOrderIsReported() {
        assertEquals(UmsatzFormCheck.Invalid("Betrag bitte als Zahl eingeben, z. B. 12,50."), checkUmsatzForm("kein Datum", "", amount = "0"))
        assertEquals(UmsatzFormCheck.Invalid("Betrag bitte als Zahl eingeben, z. B. 12,50."), checkUmsatzForm("12.03.2026", "Bäckerei", amount = "zwölf"))
        assertEquals(UmsatzFormCheck.Invalid("Händler fehlt."), checkUmsatzForm("kein Datum", " ", amount = "1"))
        assertEquals(UmsatzFormCheck.Invalid("Datum bitte als TT.MM.JJJJ eingeben."), checkUmsatzForm("31.02.2026", "Bäckerei", amount = "1"))
    }
}
