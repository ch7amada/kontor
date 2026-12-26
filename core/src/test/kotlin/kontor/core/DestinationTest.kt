package kontor.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DestinationTest {
    @Test
    fun routesAreTheAsciiNamesOfTheFourScreens() {
        assertEquals(
            listOf("uebersicht", "umsaetze", "pruefen", "einstellungen"),
            Destination.entries.map { it.route },
        )
    }

    @Test
    fun everyRouteMapsBackToItsDestination() {
        Destination.entries.forEach { assertEquals(it, Destination.fromRoute(it.route)) }
    }

    @Test
    fun unknownOrMissingRoutesMapToNothing() {
        assertNull(Destination.fromRoute("gibtsnicht"))
        assertNull(Destination.fromRoute(""))
        assertNull(Destination.fromRoute(null))
    }
}
