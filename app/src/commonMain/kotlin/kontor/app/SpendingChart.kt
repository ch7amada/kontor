package kontor.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kontor.shared.CategorySpendingDto
import kontor.shared.SpendingDto
import kontor.shared.barFractions
import kontor.shared.canGoToNextMonth
import kontor.shared.describeCategorySpending
import kontor.shared.formatEuro
import kontor.shared.germanMonthLabel
import kontor.shared.nextMonth
import kontor.shared.previousMonth
import kontor.shared.reviewWaitingLabel
import kontor.shared.sharePercent
import kotlinx.datetime.YearMonth

/**
 * The month's spending in one card: the month switcher, the total (every outgoing Umsatz on any Konto, net of
 * Erstattungen per Kategorie) and one bar per Kategorie.
 *
 * [shownMonth] is the month last asked for, which can run ahead of [spending] while the server answers; stepping from
 * it means quick taps don't repeat a month. Next stops at the server's current month.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SpendingCard(spending: SpendingDto, shownMonth: YearMonth, onSelect: (YearMonth) -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Ausgaben", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // Slides left or right with the direction of the step.
                    AnimatedContent(
                        targetState = shownMonth,
                        transitionSpec = {
                            val sign = if (targetState > initialState) 1 else -1
                            (slideInHorizontally { it / 3 * sign } + fadeIn()) togetherWith (slideOutHorizontally { -it / 3 * sign } + fadeOut())
                        },
                        label = "month",
                    ) { month ->
                        Text(
                            germanMonthLabel(month),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
                FilledTonalIconButton(onClick = { onSelect(previousMonth(shownMonth)) }, shapes = IconButtonDefaults.shapes()) {
                    Icon(KontorIcons.ChevronLeft, contentDescription = "Vormonat")
                }
                FilledTonalIconButton(
                    onClick = { onSelect(nextMonth(shownMonth)) },
                    enabled = canGoToNextMonth(shownMonth, spending.currentMonth),
                    shapes = IconButtonDefaults.shapes(),
                ) {
                    Icon(KontorIcons.ChevronRight, contentDescription = "Folgemonat")
                }
            }
            AnimatedContent(targetState = spending.totalCents, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "total") { total ->
                Text(formatEuro(total), style = MaterialTheme.typography.displayMediumEmphasized)
            }
            Text("Nach Kategorie", style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.semantics { heading() })
            if (spending.categories.isEmpty()) {
                Text("Keine Ausgaben in diesem Monat.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val fractions = barFractions(spending.categories)
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    spending.categories.forEachIndexed { index, category ->
                        CategoryBar(category, fractions[index], spending.totalCents)
                    }
                }
            }
        }
    }
}

/**
 * One Kategorie as a pill-shaped bar: one hue (the theme's primary) because the bars differ in amount, not in kind; the
 * bucket "Ohne Kategorie" is the neutral outline color. Name, amount and share are text, never inside the color.
 * Each row reads out as one sentence for screen readers.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CategoryBar(category: CategorySpendingDto, fraction: Float, totalCents: Long) {
    // A tiny category stays visible as a stub; the exact amount is in the label anyway.
    val target = fraction.coerceIn(0.03f, 1f)
    val animated by animateFloatAsState(target, MaterialTheme.motionScheme.slowSpatialSpec(), label = "bar")
    val uncategorized = category.categoryId == null
    val fill = if (uncategorized) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
    Row(
        Modifier.semantics(mergeDescendants = true) { contentDescription = describeCategorySpending(category, totalCents) },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (uncategorized) {
            ShapeIcon(
                MaterialShapes.Circle.toShape(),
                MaterialTheme.colorScheme.surfaceContainerHighest,
                MaterialTheme.colorScheme.onSurfaceVariant,
                Modifier.clearAndSetSemantics { },
                icon = KontorIcons.Label,
                size = 36.dp,
            )
        } else {
            NameAvatar(category.name, Modifier.clearAndSetSemantics { }, size = 36.dp)
        }
        Column(Modifier.weight(1f).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Name, share and amount sit on one baseline.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    category.name, Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${sharePercent(category.spentCents, totalCents)} %",
                    Modifier.alignByBaseline(),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(formatEuro(category.spentCents), Modifier.alignByBaseline(), style = MaterialTheme.typography.titleSmallEmphasized)
            }
            Box(Modifier.fillMaxWidth().height(12.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)) {
                Box(Modifier.fillMaxWidth(animated).fillMaxHeight().background(fill, CircleShape))
            }
        }
    }
}

/** How many emails wait in Prüfen; tapping opens Prüfen. Lights up in tertiary while something waits. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReviewCountCard(count: Int, onOpen: () -> Unit) {
    val waiting = count > 0
    val colors = MaterialTheme.colorScheme
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = if (waiting) colors.tertiaryContainer else colors.surfaceContainerLow,
            contentColor = if (waiting) colors.onTertiaryContainer else colors.onSurfaceVariant,
        ),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (waiting) {
                ShapeIcon(MaterialShapes.Sunny.toShape(), colors.tertiary, colors.onTertiary, text = count.toString(), size = 48.dp)
            } else {
                ShapeIcon(MaterialShapes.Clover4Leaf.toShape(), colors.surfaceContainerHighest, colors.primary, icon = KontorIcons.Check, size = 48.dp)
            }
            Text(reviewWaitingLabel(count), style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.weight(1f))
            Icon(KontorIcons.ChevronRight, contentDescription = null)
        }
    }
}
