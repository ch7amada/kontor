package kontor.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import kontor.shared.reviewWaitingLabel
import kotlinx.datetime.YearMonth

/** Previous / next month around the label of the month shown ("Oktober 2026"). Next stops at the current month. */
@Composable
fun MonthSwitcher(spending: SpendingDto, onSelect: (YearMonth) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        IconButton(onClick = { onSelect(kontor.shared.previousMonth(spending.month)) }) {
            Icon(KontorIcons.ChevronLeft, contentDescription = "Vormonat")
        }
        Text(
            germanMonthLabel(spending.month),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        IconButton(
            onClick = { onSelect(kontor.shared.nextMonth(spending.month)) },
            enabled = canGoToNextMonth(spending.month, spending.currentMonth),
        ) {
            Icon(KontorIcons.ChevronRight, contentDescription = "Folgemonat")
        }
    }
}

/** The month's spending as one number: every outgoing Umsatz on any Konto, net of Erstattungen per Kategorie. */
@Composable
fun SpendingTotalCard(spending: SpendingDto) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Ausgaben im ${germanMonthLabel(spending.month)}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(formatEuro(spending.totalCents), style = MaterialTheme.typography.displayMedium)
        }
    }
}

/**
 * Spending per Kategorie as horizontal bars: one hue (the theme's primary) because the bars differ in amount, not in
 * kind; the bucket "Ohne Kategorie" is the neutral outline color. Name and amount are text, never inside the color.
 * Each row reads out as one sentence for screen readers.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SpendingChartCard(spending: SpendingDto) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Nach Kategorie", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (spending.categories.isEmpty()) {
                Text("Keine Ausgaben in diesem Monat.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val fractions = barFractions(spending.categories)
                spending.categories.forEachIndexed { index, category ->
                    CategoryBar(category, fractions[index], spending.totalCents)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CategoryBar(category: CategorySpendingDto, fraction: Float, totalCents: Long) {
    // A tiny category stays visible as a stub; the exact amount is in the label anyway.
    val target = fraction.coerceIn(0.02f, 1f)
    val animated by animateFloatAsState(target, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "bar")
    val fill = if (category.categoryId == null) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
    // 4dp rounded at the data end only, flat at the baseline (start), 2dp track gap not needed: one bar per row.
    val dataEnd = RoundedCornerShape(topStart = CornerSize(0.dp), bottomStart = CornerSize(0.dp), topEnd = CornerSize(4.dp), bottomEnd = CornerSize(4.dp))
    Column(
        Modifier.semantics(mergeDescendants = true) { contentDescription = describeCategorySpending(category, totalCents) },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
            Text(category.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(formatEuro(category.spentCents), style = MaterialTheme.typography.titleSmall)
        }
        Box(Modifier.clearAndSetSemantics { }.fillMaxWidth().height(10.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, dataEnd)) {
            Box(Modifier.fillMaxWidth(animated).fillMaxHeight().background(fill, dataEnd))
        }
    }
}

/** How many emails wait in Prüfen; tapping opens Prüfen. */
@Composable
fun ReviewCountCard(count: Int, onOpen: () -> Unit) {
    val waiting = count > 0
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (waiting) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (waiting) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(KontorIcons.CheckCircle, contentDescription = null)
            Text(reviewWaitingLabel(count), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        }
    }
}
