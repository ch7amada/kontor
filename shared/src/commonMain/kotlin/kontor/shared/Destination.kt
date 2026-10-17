package kontor.shared

/** The four screens of the apps. [route] is also what the web app shows after the `#` in its URL. */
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
