package kontor.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import kontor.shared.DataState
import kontor.shared.offlineMarker
import kotlinx.datetime.TimeZone
import kotlin.time.Clock

/** The content column stops growing here; wider windows (the web) center it. */
private val ContentMaxWidth = 840.dp

/**
 * The frame every destination shares: a large flexible top app bar that collapses on scroll, and one centered lazy
 * column whose items are spaced 12dp apart. [header] stays pinned between the bar and the list (e.g. search and
 * filters). [offline] is the state the screen shows; while it is stale, its offline marker is pinned above the header.
 * (As a list item the marker would land above a list that is already showing, since the list keeps its first visible
 * item in place, so going offline would look like nothing happened.) [bottomPadding] keeps the last item clear of a floating action button. [listState] lets the screen scroll
 * the list; [snackbarHostState] shows its confirmations above the FAB.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun KontorScreen(
    title: String,
    subtitle: String? = null,
    floatingActionButton: @Composable () -> Unit = {},
    bottomPadding: Dp = 32.dp,
    header: (@Composable () -> Unit)? = null,
    offline: DataState<*>? = null,
    listState: LazyListState = rememberLazyListState(),
    snackbarHostState: SnackbarHostState? = null,
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        // The top app bar takes the status bar; the content and the FAB keep clear of what the Shell's bars did not
        // consume (the navigation bar beside a rail, the keyboard, a landscape cutout).
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
        topBar = {
            // Centered in the same max width and inside the same horizontal insets as the content, so the title lines
            // up with the column at every width and orientation. The bar keeps the surface color when scrolled, so its
            // narrower width never shows as a band.
            Box(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                contentAlignment = Alignment.TopCenter,
            ) {
                LargeFlexibleTopAppBar(
                    title = { Text(title) },
                    modifier = Modifier.widthIn(max = ContentMaxWidth),
                    windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top),
                    subtitle = subtitle?.let { { Text(it) } },
                    colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surface),
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        floatingActionButton = floatingActionButton,
        snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            val stale = offline as? DataState.Stale<*>
            if (stale != null || header != null) {
                Column(
                    Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    stale?.let { OfflineMarker(it) }
                    header?.invoke()
                }
            }
            LazyColumn(
                Modifier.widthIn(max = ContentMaxWidth).fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

/** A section title in the primary color, with the number of entries as a small pill when given. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SectionHeader(title: String, count: Int? = null, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(start = 4.dp, top = 12.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.primary)
        if (count != null && count > 0) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Text(
                    count.toString(),
                    Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

/** An icon or a short text centered in a filled Material shape: the leading visual of rows, cards and empty states. */
@Composable
fun ShapeIcon(
    shape: Shape,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    text: String? = null,
    size: Dp = 40.dp,
) {
    Box(modifier.size(size).background(containerColor, shape), contentAlignment = Alignment.Center) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(size * 0.5f))
        } else if (text != null) {
            Text(
                text,
                style = if (size >= 56.dp) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

/** The shapes avatars cycle through; picked by a stable hash, so one Händler or Kategorie always looks the same. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val avatarPolygons: List<RoundedPolygon>
    get() = listOf(
        MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny, MaterialShapes.Cookie6Sided,
        MaterialShapes.Pentagon, MaterialShapes.Gem, MaterialShapes.Arch, MaterialShapes.SoftBurst,
    )

private fun stableHash(key: String): Int = key.fold(7) { acc, c -> acc * 31 + c.code } and Int.MAX_VALUE

/** The first letter or digit of [name], upper-cased, for an avatar. */
fun initialOf(name: String): String = name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"

/**
 * A colorful avatar for [key] (a Händler or Kategorie name): its initial in one of the expressive shapes, in one of the
 * theme's avatar color pairs ([LocalAvatarColors]). Purely decorative; the name is always shown as text next to it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NameAvatar(key: String, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val hash = stableHash(key)
    val palette = LocalAvatarColors.current.ifEmpty { listOf(MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer) }
    val (container, content) = palette[hash % palette.size]
    val polygons = avatarPolygons
    ShapeIcon(polygons[(hash / 3) % polygons.size].toShape(), container, content, modifier, text = initialOf(key), size = size)
}

/** One choice of a [ConnectedChoice]. */
data class Choice<T>(val value: T, val label: String, val icon: ImageVector? = null)

/**
 * A single-select row of connected toggle buttons (the Expressive connected button group): the selected one turns into
 * a pill, its neighbors keep their inner corners. Used wherever exactly one of a few options applies.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> ConnectedChoice(
    choices: List<Choice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    // Where the buttons get narrow (a card inside a dialog, a large font), the labels need the room more than the icons:
    // a label may wrap between words, but without this "Einnahme" would break mid-word.
    val labelStyle = MaterialTheme.typography.labelLarge
    val widestWord = choices.flatMap { it.label.split(' ') }.maxOfOrNull { textWidth(it, labelStyle) } ?: 0.dp
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val buttonContent = (maxWidth - ButtonGroupDefaults.ConnectedSpaceBetween * (choices.size - 1)) / choices.size - 24.dp
        val showIcons = widestWord + ToggleButtonDefaults.IconSize + ToggleButtonDefaults.IconSpacing <= buttonContent
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            choices.forEachIndexed { index, choice ->
                val checked = choice.value == selected
                ToggleButton(
                    checked = checked,
                    onCheckedChange = { onSelect(choice.value) },
                    enabled = enabled,
                    shapes = when {
                        choices.size == 1 -> ToggleButtonDefaults.shapes()
                        index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        index == choices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                    // Narrower than the default 24dp, and a label may wrap: "Einnahme" must stay whole at a large font scale.
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    val icon = if (checked) KontorIcons.Check else choice.icon
                    if (icon != null && showIcons) {
                        Icon(icon, contentDescription = null, modifier = Modifier.size(ToggleButtonDefaults.IconSize))
                        Spacer(Modifier.width(ToggleButtonDefaults.IconSpacing))
                    }
                    Text(choice.label, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** How wide [text] sets on one line in [style], for layouts that must keep a label whole. */
@Composable
internal fun textWidth(text: String, style: TextStyle): Dp {
    val measurer = rememberTextMeasurer()
    val px = remember(text, style, measurer) { measurer.measure(text, style, maxLines = 1).size.width }
    return with(LocalDensity.current) { px.toDp() }
}

/**
 * The colors of a row in a [SegmentedGroup]: a tonal container, so the group reads as one shape on the surface
 * (the default segmented container is the surface itself, meant for lists on a container background).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun groupRowColors(): ListItemColors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)

/**
 * Rows that read as one rounded group (Expressive segmented list): small gaps between them, large corners only at the
 * group's ends. [footer] is an optional last row (e.g. "add"), shaped as part of the group. Rows use [groupRowColors].
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> SegmentedGroup(
    items: List<T>,
    modifier: Modifier = Modifier,
    footer: (@Composable (ListItemShapes) -> Unit)? = null,
    row: @Composable (item: T, shapes: ListItemShapes) -> Unit,
) {
    val count = items.size + if (footer != null) 1 else 0
    // segmentedShapes gives a lone row the plain list item shape; as a group of one it is both first and last.
    val single = ListItemDefaults.shapes(shape = MaterialTheme.shapes.large)
    @Composable
    fun shapesAt(index: Int) = if (count == 1) single else ListItemDefaults.segmentedShapes(index, count)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        items.forEachIndexed { index, item -> row(item, shapesAt(index)) }
        footer?.invoke(shapesAt(count - 1))
    }
}

/**
 * A friendly centered state (empty list, all done, unreachable server): an icon in a large expressive shape, a title,
 * an optional explanation and optional actions.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StatusBlock(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    text: String? = null,
    shape: RoundedPolygon = MaterialShapes.Cookie9Sided,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ShapeIcon(shape.toShape(), containerColor, contentColor, icon = icon, size = 112.dp)
        Spacer(Modifier.size(4.dp))
        Text(title, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center)
        text?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        actions?.let { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = it) }
    }
}

/** The state of a screen whose data could not be loaded and has nothing cached: retry, or change the server address. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UnavailableBlock(onRetry: () -> Unit, onChangeServer: (() -> Unit)? = null) {
    StatusBlock(
        icon = KontorIcons.CloudOff,
        title = "Server nicht erreichbar",
        text = "Kontor versucht es weiter. Sobald der Server antwortet, erscheinen die Daten hier.",
        shape = MaterialShapes.Ghostish,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Button(onClick = onRetry, shapes = ButtonDefaults.shapes()) {
            Icon(KontorIcons.Refresh, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Erneut versuchen")
        }
        if (onChangeServer != null) TextButton(onClick = onChangeServer, shapes = ButtonDefaults.shapes()) { Text("Server-Adresse ändern") }
    }
}

/** The first load of a screen: the Expressive morphing loading indicator, centered. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoadingBlock(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 64.dp), contentAlignment = Alignment.Center) {
        ContainedLoadingIndicator(Modifier.size(72.dp))
    }
}

/** A fixed amount at the top of a dialog (e.g. the missing sum of a Lücke), with what it belongs to above it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AmountHeadline(amount: String, caption: String) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(Modifier.padding(16.dp)) {
            Text(caption, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(amount, style = MaterialTheme.typography.headlineMediumEmphasized)
        }
    }
}

/** A validation or save error inside a dialog or card. */
@Composable
fun ErrorText(message: String, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(KontorIcons.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

/** "Offline – Stand: 14:32" as a pill above stale data; draws nothing otherwise. */
@Composable
fun OfflineMarker(state: DataState<*>, modifier: Modifier = Modifier) {
    if (state !is DataState.Stale) return
    val text = offlineMarker(state.since, Clock.System.now(), TimeZone.currentSystemDefault())
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
            Row(
                Modifier.padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(KontorIcons.CloudOff, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(text, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
