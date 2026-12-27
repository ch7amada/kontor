package kontor.app

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kontor.core.Destination
import kotlinx.coroutines.launch

private val RailMinWidth = 600.dp
private val ExpandedRailMinWidth = 1000.dp

private const val FadeOutMillis = 90
private const val FadeInMillis = 210

private val fadeThroughEnter: EnterTransition =
    fadeIn(tween(FadeInMillis, delayMillis = FadeOutMillis, easing = LinearOutSlowInEasing)) +
        scaleIn(tween(FadeInMillis, delayMillis = FadeOutMillis, easing = LinearOutSlowInEasing), initialScale = 0.92f)

private val fadeThroughExit: ExitTransition = fadeOut(tween(FadeOutMillis, easing = FastOutLinearInEasing))

/** The German wording from GLOSSARY.md. */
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
 * The navigation frame, adapted to the window width: a short bottom bar on phones, an expandable rail on tablets
 * and foldables.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Shell() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val current = Destination.fromRoute(backStackEntry?.destination?.route)

    val reviewCount = rememberKontorQuery { service.reviewCount() }.value ?: 0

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

    val windowWidth = LocalWindowInfo.current.containerDpSize.width
    Box(Modifier.fillMaxSize()) {
        val useRail = windowWidth >= RailMinWidth
        val railState = rememberWideNavigationRailState(
            if (windowWidth >= ExpandedRailMinWidth) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed,
        )
        val railScope = rememberCoroutineScope()
        val railExpanded = railState.targetValue == WideNavigationRailValue.Expanded
        Scaffold(
            containerColor = MaterialTheme.colorScheme.pageColor,
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (!useRail) {
                    ShortNavigationBar(containerColor = MaterialTheme.colorScheme.pageColor) {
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
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                if (useRail) {
                    WideNavigationRail(
                        state = railState,
                        colors = WideNavigationRailDefaults.colors(containerColor = MaterialTheme.colorScheme.pageColor),
                        header = {
                            Column(Modifier.padding(start = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                IconButton(onClick = { railScope.launch { railState.toggle() } }) {
                                    Icon(
                                        if (railExpanded) KontorIcons.MenuOpen else KontorIcons.Menu,
                                        contentDescription = if (railExpanded) "Navigation einklappen" else "Navigation ausklappen",
                                    )
                                }
                                KontorBrand(showName = railExpanded)
                            }
                        },
                    ) {
                        Destination.entries.forEach { destination ->
                            WideNavigationRailItem(
                                selected = destination == current,
                                onClick = { open(destination) },
                                icon = { NavIcon(destination) },
                                label = { Text(destination.label) },
                                railExpanded = railExpanded,
                            )
                        }
                    }
                }
                NavHost(
                    navController,
                    startDestination = Destination.UEBERSICHT.route,
                    enterTransition = { fadeThroughEnter },
                    exitTransition = { fadeThroughExit },
                    popEnterTransition = { fadeThroughEnter },
                    popExitTransition = { fadeThroughExit },
                    predictivePopEnterTransition = { fadeThroughEnter },
                    predictivePopExitTransition = { fadeThroughExit },
                    modifier = Modifier.weight(1f).then(
                        if (useRail) Modifier.consumeWindowInsets(WindowInsets.systemBars.only(WindowInsetsSides.Start)) else Modifier,
                    ),
                ) {
                    composable(Destination.UEBERSICHT.route) { UebersichtScreen(onOpenPruefen = { open(Destination.PRUEFEN) }) }
                    composable(Destination.UMSAETZE.route) { UmsaetzeScreen() }
                    composable(Destination.PRUEFEN.route) { PruefenScreen() }
                    composable(Destination.EINSTELLUNGEN.route) { EinstellungenScreen() }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun KontorBrand(showName: Boolean, modifier: Modifier = Modifier, size: Dp = 48.dp) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ShapeIcon(
            MaterialShapes.Cookie9Sided.toShape(),
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.onPrimary,
            text = "K",
            size = size,
        )
        if (showName) Text("Kontor", style = MaterialTheme.typography.titleLargeEmphasized, color = MaterialTheme.colorScheme.onSurface)
    }
}
