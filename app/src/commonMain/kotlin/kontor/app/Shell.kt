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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kontor.shared.Destination
import kontor.shared.StatusDto
import kotlinx.coroutines.launch

/** Below this window width (compact) the destinations sit in a bottom bar; from it on (medium and up) in a rail. */
private val RailMinWidth = 600.dp

/** From this window width on (expanded) the rail starts expanded, with labels beside the icons. */
private val ExpandedRailMinWidth = 1000.dp

/*
 * Fade-through between the top-level destinations (Material motion): the old screen fades out over the first 90 ms,
 * then the new one fades in while growing from 92 %. No lateral slide or shrink, which would imply a hierarchy the
 * destinations do not have. The same transition is used for a predictive back gesture, which scrubs it with the
 * finger and runs it backwards on cancel; navigation-compose's defaults (a 700 ms crossfade, and the old screen
 * shrinking over a barely visible new one during the gesture) looked muddled.
 */
private const val FadeOutMillis = 90
private const val FadeInMillis = 210

private val fadeThroughEnter: EnterTransition =
    fadeIn(tween(FadeInMillis, delayMillis = FadeOutMillis, easing = LinearOutSlowInEasing)) +
        scaleIn(tween(FadeInMillis, delayMillis = FadeOutMillis, easing = LinearOutSlowInEasing), initialScale = 0.92f)

private val fadeThroughExit: ExitTransition = fadeOut(tween(FadeOutMillis, easing = FastOutLinearInEasing))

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
 * The navigation frame, adapted to the window width on both platforms: a short bottom bar on phones and narrow
 * browser windows, an expandable rail from medium width on.
 *
 * @param serverUrl the server in use, shown in Einstellungen next to [onChangeServer] (null where it cannot change).
 * @param onNavController receives the controller once, so the web host can bind it to the browser history.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Shell(
    api: KontorApi,
    serverUrl: String,
    onChangeServer: (() -> Unit)?,
    onNavController: suspend (NavHostController) -> Unit = {},
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val current = Destination.fromRoute(backStackEntry?.destination?.route)

    // The number of emails waiting in Prüfen (status.mailbox.reviewCount), shown as a badge. Read through the offline
    // cache, so it keeps its last value offline; reloaded after every write (refreshAll) and whenever the screen changes.
    val statusResource = rememberResource("api/status", StatusDto.serializer())
    val reviewCount = statusResource.state.valueOrNull?.mailbox?.reviewCount ?: 0
    LaunchedEffect(current) { statusResource.refresh() }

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

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val useRail = maxWidth >= RailMinWidth
        val railState = rememberWideNavigationRailState(
            if (maxWidth >= ExpandedRailMinWidth) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed,
        )
        val railScope = rememberCoroutineScope()
        val railExpanded = railState.targetValue == WideNavigationRailValue.Expanded
        // Insets: the bottom bar pads itself by the navigation bar and the rail by the start and vertical system bars;
        // each screen's top app bar takes the status bar. What a bar covered is consumed here, so the screens' own
        // scaffolds only pad by what is left (the navigation bar beside a rail, the keyboard).
        Scaffold(
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (!useRail) {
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
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                if (useRail) {
                    WideNavigationRail(
                        state = railState,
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
                    composable(Destination.UEBERSICHT.route) { UebersichtScreen(api, onChangeServer, onOpenPruefen = { open(Destination.PRUEFEN) }) }
                    composable(Destination.UMSAETZE.route) { UmsaetzeScreen(api, onChangeServer) }
                    composable(Destination.PRUEFEN.route) { PruefenScreen(api) }
                    composable(Destination.EINSTELLUNGEN.route) { EinstellungenScreen(api, serverUrl, onChangeServer) }
                }
                // After the NavHost, so the graph exists when the host binds the controller (the Scaffold content is composed later).
                LaunchedEffect(navController) { onNavController(navController) }
            }
        }
    }
}

/** The app's mark: a "K" in the indigo cookie shape, with the name beside it when there is room. */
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
