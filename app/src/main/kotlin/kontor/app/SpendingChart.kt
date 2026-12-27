package kontor.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kontor.core.CategorySpending
import kontor.core.Spending
import kontor.core.SpendingPeriod
import kontor.core.barFractions
import kontor.core.canGoToNextMonth
import kontor.core.categorySharePercent
import kontor.core.describeCategorySpending
import kontor.core.formatEuro
import kontor.core.formatSignedEuro
import kontor.core.germanDateRangeLabel
import kontor.core.germanDurationLabel
import kontor.core.germanMonthLabel
import kontor.core.nextMonth
import kontor.core.previousMonth
import kontor.core.reviewWaitingLabel
import kontor.core.spendingEmptyLabel
import kotlinx.datetime.YearMonth

private val SummaryOuterCorner = 28.dp
private val SummaryInnerCorner = 4.dp
private val SummaryTopShape = RoundedCornerShape(SummaryOuterCorner, SummaryOuterCorner, SummaryInnerCorner, SummaryInnerCorner)
private val SummaryStartShape = RoundedCornerShape(SummaryInnerCorner, SummaryInnerCorner, SummaryInnerCorner, SummaryOuterCorner)
private val SummaryEndShape = RoundedCornerShape(SummaryInnerCorner, SummaryInnerCorner, SummaryOuterCorner, SummaryInnerCorner)

private enum class SpendingPeriodMode { MONTH, CUSTOM }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SpendingSection(
    spending: Spending,
    shownPeriod: SpendingPeriod,
    onSelectMonth: (YearMonth) -> Unit,
    onSwitchToMonthly: () -> Unit,
    onPickCustomRange: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val mode = when (shownPeriod) {
        is SpendingPeriod.Month -> SpendingPeriodMode.MONTH
        is SpendingPeriod.CustomRange -> SpendingPeriodMode.CUSTOM
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ConnectedChoice(
            choices = listOf(
                Choice(SpendingPeriodMode.MONTH, "Monat"),
                Choice(SpendingPeriodMode.CUSTOM, "Zeitraum", KontorIcons.CalendarMonth),
            ),
            selected = mode,
            onSelect = { selected ->
                when (selected) {
                    SpendingPeriodMode.MONTH -> if (mode != SpendingPeriodMode.MONTH) onSwitchToMonthly()
                    SpendingPeriodMode.CUSTOM -> onPickCustomRange()
                }
            },
        )
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            Surface(Modifier.fillMaxWidth(), shape = SummaryTopShape, color = colors.groupColor) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (shownPeriod) {
                        is SpendingPeriod.Month -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text("Monatsbilanz", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                                    AnimatedContent(
                                        targetState = shownPeriod.month,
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
                                FilledTonalIconButton(onClick = { onSelectMonth(previousMonth(shownPeriod.month)) }, shapes = IconButtonDefaults.shapes()) {
                                    Icon(KontorIcons.ChevronLeft, contentDescription = "Vormonat")
                                }
                                FilledTonalIconButton(
                                    onClick = { onSelectMonth(nextMonth(shownPeriod.month)) },
                                    enabled = canGoToNextMonth(shownPeriod.month, spending.currentMonth),
                                    shapes = IconButtonDefaults.shapes(),
                                ) {
                                    Icon(KontorIcons.ChevronRight, contentDescription = "Folgemonat")
                                }
                            }
                        }
                        is SpendingPeriod.CustomRange -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(
                                    Modifier.weight(1f)
                                        .clip(MaterialTheme.shapes.medium)
                                        .clickable(onClickLabel = "Zeitraum ändern", onClick = onPickCustomRange)
                                        .padding(vertical = 2.dp),
                                ) {
                                    Text(
                                        "Zeitraum · ${germanDurationLabel(shownPeriod.from, shownPeriod.to)}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.onSurfaceVariant,
                                    )
                                    Text(
                                        germanDateRangeLabel(shownPeriod.from, shownPeriod.to),
                                        style = MaterialTheme.typography.titleLargeEmphasized,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                                FilledTonalIconButton(onClick = onPickCustomRange, shapes = IconButtonDefaults.shapes()) {
                                    Icon(KontorIcons.Edit, contentDescription = "Zeitraum ändern")
                                }
                            }
                        }
                    }
                    AnimatedContent(targetState = spending.netCents, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "total") { total ->
                        Text(
                            formatSignedEuro(total),
                            style = MaterialTheme.typography.displaySmallEmphasized.unkerned,
                            color = if (total > 0) colors.incomeColor else colors.onSurface,
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                SummaryTile(
                    label = "Einnahmen",
                    amount = formatSignedEuro(spending.incomeCents),
                    icon = KontorIcons.TrendingUp,
                    accent = colors.incomeColor,
                    amountColor = if (spending.incomeCents > 0) colors.incomeColor else colors.onSurfaceVariant,
                    shape = SummaryStartShape,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                SummaryTile(
                    label = "Ausgaben",
                    amount = if (spending.expenseCents > 0) formatEuro(-spending.expenseCents) else formatEuro(0),
                    icon = KontorIcons.TrendingDown,
                    accent = colors.primary,
                    amountColor = if (spending.expenseCents > 0) colors.onSurface else colors.onSurfaceVariant,
                    shape = SummaryEndShape,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
        SectionHeader("Nach Kategorie")
        if (spending.categories.isEmpty()) {
            Text(spendingEmptyLabel(shownPeriod), Modifier.padding(horizontal = 4.dp), color = colors.onSurfaceVariant)
        } else {
            val fractions = barFractions(spending.categories)
            SegmentedGroup(spending.categories.zip(fractions)) { (category, fraction), shapes ->
                Surface(Modifier.fillMaxWidth(), shape = shapes.shape, color = colors.groupColor) {
                    CategoryBar(category, fraction, spending.incomeCents, spending.expenseCents, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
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
    shape: Shape,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier.semantics(mergeDescendants = true) { },
        shape = shape,
        color = MaterialTheme.colorScheme.groupColor,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(amount, style = MaterialTheme.typography.titleMediumEmphasized, color = amountColor)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CategoryBar(category: CategorySpending, fraction: Float, incomeCents: Long, expenseCents: Long, modifier: Modifier = Modifier) {
    val target = fraction.coerceIn(0.03f, 1f)
    val animated = animateFloatAsState(target, MaterialTheme.motionScheme.slowSpatialSpec(), label = "bar")
    val uncategorized = category.categoryId == null
    val income = category.netCents > 0
    val colors = MaterialTheme.colorScheme
    val shareStyle = MaterialTheme.typography.labelMedium.tabular
    val fill = when {
        uncategorized -> colors.outline
        income -> colors.incomeColor
        else -> colors.primary
    }
    Row(
        modifier.semantics(mergeDescendants = true) { contentDescription = describeCategorySpending(category, incomeCents, expenseCents) },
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
            )
        } else {
            NameAvatar(category.name, AvatarKind.CATEGORY, Modifier.clearAndSetSemantics { })
        }
        Column(Modifier.weight(1f).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    category.name, Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    formatSignedEuro(category.netCents),
                    Modifier.alignByBaseline(),
                    style = MaterialTheme.typography.titleSmallEmphasized.tabular,
                    color = if (income) colors.incomeColor else colors.onSurface,
                )
            }
            val track = colors.surfaceContainerHighest
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(
                    Modifier.weight(1f).height(8.dp).drawBehind {
                        drawPill(track, size.width)
                        // Read here so the animation only redraws the bar. The spring overshoots, hence the limit.
                        drawPill(fill, size.width * animated.value.coerceIn(0f, 1f))
                    },
                )
                // As wide as the widest share, so every bar has the same track length.
                Text(
                    "${categorySharePercent(category, incomeCents, expenseCents)} %",
                    Modifier.width(textWidth("100 %", shareStyle)),
                    style = shareStyle,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun DrawScope.drawPill(color: Color, width: Float) =
    drawRoundRect(color, size = Size(width, size.height), cornerRadius = CornerRadius(minOf(width, size.height) / 2))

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
            containerColor = if (waiting) colors.tertiaryContainer else colors.groupColor,
            contentColor = if (waiting) colors.onTertiaryContainer else colors.onSurfaceVariant,
        ),
    ) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (waiting) {
                ShapeIcon(MaterialShapes.Sunny.toShape(), colors.tertiary, colors.onTertiary, text = count.toString(), size = 40.dp)
            } else {
                ShapeIcon(MaterialShapes.Clover4Leaf.toShape(), colors.surfaceContainerHighest, colors.primary, icon = KontorIcons.Check, size = 40.dp)
            }
            Text(reviewWaitingLabel(count), style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.weight(1f))
            Icon(KontorIcons.ChevronRight, contentDescription = null)
        }
    }
}
