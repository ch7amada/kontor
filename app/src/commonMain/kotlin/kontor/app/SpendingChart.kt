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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import kontor.shared.categorySharePercent
import kontor.shared.describeCategorySpending
import kontor.shared.formatEuro
import kontor.shared.formatSignedEuro
import kontor.shared.germanMonthLabel
import kontor.shared.nextMonth
import kontor.shared.previousMonth
import kontor.shared.reviewWaitingLabel
import kotlinx.datetime.YearMonth

/**
 * The month's balance in one card: the month switcher, the signed net total (every Umsatz on any Konto, Einnahmen
 * minus Ausgaben), a compact Einnahmen / Ausgaben summary and one signed bar per Kategorie.
 *
 * [shownMonth] is the month last asked for, which can run ahead of [spending] while the server answers; stepping from
 * it means quick taps don't repeat a month. Next stops at the server's current month.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SpendingCard(spending: SpendingDto, shownMonth: YearMonth, onSelect: (YearMonth) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
    ) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Monatsbilanz", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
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
            AnimatedContent(targetState = spending.netCents, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "total") { total ->
                Text(
                    formatSignedEuro(total),
                    style = MaterialTheme.typography.displayMediumEmphasized,
                    color = if (total > 0) colors.tertiary else colors.onSurface,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryTile(
                    label = "Einnahmen",
                    amount = formatSignedEuro(spending.incomeCents),
                    icon = KontorIcons.TrendingUp,
                    accent = colors.tertiary,
                    amountColor = if (spending.incomeCents > 0) colors.tertiary else colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                SummaryTile(
                    label = "Ausgaben",
                    amount = if (spending.expenseCents > 0) formatEuro(-spending.expenseCents) else formatEuro(0),
                    icon = KontorIcons.TrendingDown,
                    accent = colors.primary,
                    amountColor = if (spending.expenseCents > 0) colors.onSurface else colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
            Text("Nach Kategorie", style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.semantics { heading() })
            if (spending.categories.isEmpty()) {
                Text("Keine Umsätze in diesem Monat.", color = colors.onSurfaceVariant)
            } else {
                val fractions = barFractions(spending.categories)
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    spending.categories.forEachIndexed { index, category ->
                        CategoryBar(category, fractions[index], spending.incomeCents, spending.expenseCents)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SummaryTile(
    label: String,
    amount: String,
    icon: ImageVector,
    accent: Color,
    amountColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier.semantics(mergeDescendants = true) { },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(amount, style = MaterialTheme.typography.titleMediumEmphasized, color = amountColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * One Kategorie as a pill-shaped bar: tertiary for net income, primary for net spending, and the neutral outline color
 * for "Ohne Kategorie". Name, signed amount and share are text, never inside the color.
 * Each row reads out as one sentence for screen readers.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CategoryBar(category: CategorySpendingDto, fraction: Float, incomeCents: Long, expenseCents: Long) {
    // A tiny category stays visible as a stub; the exact amount is in the label anyway.
    val target = fraction.coerceIn(0.03f, 1f)
    val animated by animateFloatAsState(target, MaterialTheme.motionScheme.slowSpatialSpec(), label = "bar")
    val uncategorized = category.categoryId == null
    val income = category.netCents > 0
    val colors = MaterialTheme.colorScheme
    val fill = when {
        uncategorized -> colors.outline
        income -> colors.tertiary
        else -> colors.primary
    }
    Row(
        Modifier.semantics(mergeDescendants = true) { contentDescription = describeCategorySpending(category, incomeCents, expenseCents) },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (uncategorized) {
            ShapeIcon(
                MaterialShapes.Circle.toShape(),
                colors.surfaceContainerHighest,
                colors.onSurfaceVariant,
                Modifier.clearAndSetSemantics { },
                icon = KontorIcons.Label,
                size = 36.dp,
            )
        } else {
            NameAvatar(category.name, Modifier.clearAndSetSemantics { }, size = 36.dp)
        }
        Column(Modifier.weight(1f).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Name, share and signed amount sit on one baseline.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    category.name, Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${categorySharePercent(category, incomeCents, expenseCents)} %",
                    Modifier.alignByBaseline(),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    formatSignedEuro(category.netCents),
                    Modifier.alignByBaseline(),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = if (income) colors.tertiary else colors.onSurface,
                )
            }
            Box(Modifier.fillMaxWidth().height(12.dp).background(colors.surfaceContainerHighest, CircleShape)) {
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
