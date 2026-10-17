package kontor.app

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kontor.shared.Destination
import kotlinx.coroutines.launch

/** How the four [Destination]s are offered: a bottom bar on Android, a rail on the web. */
enum class NavigationStyle { Bar, Rail }

/** The German wording from the GLOSSARY.md table (plus the two screens that are not glossary terms). */
val Destination.label: String
    get() = when (this) {
        Destination.UEBERSICHT -> "Übersicht"
        Destination.UMSAETZE -> "Umsätze"
        Destination.PRUEFEN -> "Prüfen"
        Destination.EINSTELLUNGEN -> "Einstellungen"
    }

private val Destination.icon: ImageVector
    get() = when (this) {
        Destination.UEBERSICHT -> KontorIcons.Dashboard
        Destination.UMSAETZE -> KontorIcons.List
        Destination.PRUEFEN -> KontorIcons.CheckCircle
        Destination.EINSTELLUNGEN -> KontorIcons.Settings
    }

/**
 * @param onNavController receives the controller once, so the web host can bind it to the browser history.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Shell(
    api: KontorApi,
    navigationStyle: NavigationStyle,
    onChangeServer: (() -> Unit)?,
    onNavController: suspend (NavHostController) -> Unit = {},
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val current = Destination.fromRoute(backStackEntry?.destination?.route)

    // The number of emails waiting in Prüfen (status.mailbox.reviewCount), shown as a badge. Refreshed whenever the screen changes.
    val scope = rememberCoroutineScope()
    var reviewCount by remember { mutableStateOf(0) }
    fun refreshReviewCount() {
        scope.launch { runCatching { api.status().mailbox.reviewCount }.onSuccess { reviewCount = it } }
    }
    LaunchedEffect(api, current) { refreshReviewCount() }

    @Composable
    fun NavIcon(destination: Destination) {
        if (destination == Destination.PRUEFEN && reviewCount > 0) {
            BadgedBox(badge = { Badge { Text(reviewCount.toString()) } }) { Icon(destination.icon, contentDescription = null) }
        } else {
            Icon(destination.icon, contentDescription = null)
        }
    }

    fun open(destination: Destination) {
        navController.navigate(destination.route) {
            popUpTo(Destination.UEBERSICHT.route) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (navigationStyle == NavigationStyle.Bar) {
                ShortNavigationBar {
                    Destination.entries.forEach { destination ->
                        ShortNavigationBarItem(
                            selected = destination == current,
                            onClick = { open(destination) },
                            icon = { NavIcon(destination) },
                            label = { Text(destination.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding)) {
            if (navigationStyle == NavigationStyle.Rail) {
                WideNavigationRail {
                    Destination.entries.forEach { destination ->
                        WideNavigationRailItem(
                            selected = destination == current,
                            onClick = { open(destination) },
                            icon = { NavIcon(destination) },
                            label = { Text(destination.label) },
                            railExpanded = false,
                        )
                    }
                }
            }
            NavHost(navController, startDestination = Destination.UEBERSICHT.route, modifier = Modifier.weight(1f)) {
                composable(Destination.UEBERSICHT.route) { UebersichtScreen(api, onChangeServer, onOpenPruefen = { open(Destination.PRUEFEN) }) }
                composable(Destination.UMSAETZE.route) { UmsaetzeScreen(api, onChangeServer) }
                composable(Destination.PRUEFEN.route) { PruefenScreen(api, onChanged = ::refreshReviewCount) }
                composable(Destination.EINSTELLUNGEN.route) { EinstellungenScreen(api) }
            }
            // After the NavHost, so the graph exists when the host binds the controller (the Scaffold content is composed later).
            LaunchedEffect(navController) { onNavController(navController) }
        }
    }
}
