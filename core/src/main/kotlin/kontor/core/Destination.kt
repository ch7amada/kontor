package kontor.core

/** The four top-level screens of Kontor. */
enum class Destination(val route: String) {
    UEBERSICHT("uebersicht"),
    UMSAETZE("umsaetze"),
    PRUEFEN("pruefen"),
    EINSTELLUNGEN("einstellungen"),
    ;

    companion object {
        fun fromRoute(route: String?): Destination? = entries.firstOrNull { it.route == route }
    }
}
