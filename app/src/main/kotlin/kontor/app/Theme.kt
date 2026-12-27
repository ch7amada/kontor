package kontor.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.ktx.DynamicScheme
import com.materialkolor.palettes.TonalPalette
import com.materialkolor.scheme.DynamicScheme
import com.materialkolor.toColorScheme
import kontor.android.R

/** The one fixed seed color (Indigo); Kontor derives its whole palette from it. No dynamic color. */
val KontorSeedColor = Color(0xFF4F5BD5)

private val GoogleSansFlex = FontFamily(
    Font(R.font.google_sans_flex_regular, FontWeight.Normal),
    Font(R.font.google_sans_flex_medium, FontWeight.Medium),
    Font(R.font.google_sans_flex_bold, FontWeight.Bold),
)

/**
 * Material 3 Expressive theme following the system light/dark setting.
 * Indigo primary and lime tertiary come from the 2025 Expressive palette; secondary, surfaces and outlines come from
 * the calmer Tonal Spot palette of the same seed, so lime is left to mean income or "needs your attention".
 * All text is set in Google Sans Flex, the Expressive brand face.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun KontorTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val expressive = remember(darkTheme) { seedScheme(darkTheme, PaletteStyle.Expressive) }
    val calm = remember(darkTheme) { seedScheme(darkTheme, PaletteStyle.TonalSpot) }
    val colorScheme = remember(expressive, calm) {
        expressive.toColorScheme().withCalmNeutrals(calm.toColorScheme())
            .let { if (darkTheme) it.withReadableDarkContainers(expressive, calm.secondaryPalette) else it }
    }
    val typography = remember { Typography().withFamily(GoogleSansFlex) }
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        typography = typography,
        content = content,
    )
}

private fun seedScheme(dark: Boolean, style: PaletteStyle) =
    DynamicScheme(KontorSeedColor, dark, style = style, specVersion = ColorSpec.SpecVersion.SPEC_2025)

/** The page behind every screen, including the navigation. Content sits on it in [groupColor] containers. */
val ColorScheme.pageColor: Color get() = surfaceContainer

/** Cards, list groups and the search field, lifted off [pageColor] by tone instead of shadow. */
val ColorScheme.groupColor: Color get() = surfaceBright

/** Incoming money, the same on every screen. */
val ColorScheme.incomeColor: Color get() = tertiary

/** Digits of equal width, for right-aligned amounts that stack into a column. */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

/** For large amounts: without kerning, which pulls the comma into a preceding 7 in the bold cut. */
val TextStyle.unkerned: TextStyle get() = copy(fontFeatureSettings = "\"kern\" 0")

private fun ColorScheme.withCalmNeutrals(calm: ColorScheme) = copy(
    secondary = calm.secondary,
    onSecondary = calm.onSecondary,
    secondaryContainer = calm.secondaryContainer,
    onSecondaryContainer = calm.onSecondaryContainer,
    background = calm.background,
    onBackground = calm.onBackground,
    surface = calm.surface,
    onSurface = calm.onSurface,
    surfaceVariant = calm.surfaceVariant,
    onSurfaceVariant = calm.onSurfaceVariant,
    surfaceDim = calm.surfaceDim,
    surfaceBright = calm.surfaceBright,
    surfaceContainerLowest = calm.surfaceContainerLowest,
    surfaceContainerLow = calm.surfaceContainerLow,
    surfaceContainer = calm.surfaceContainer,
    surfaceContainerHigh = calm.surfaceContainerHigh,
    surfaceContainerHighest = calm.surfaceContainerHighest,
    outline = calm.outline,
    outlineVariant = calm.outlineVariant,
)

private fun TonalPalette.color(tone: Int) = Color(tone(tone))

private fun ColorScheme.withReadableDarkContainers(scheme: DynamicScheme, secondaryPalette: TonalPalette) = copy(
    primaryContainer = scheme.primaryPalette.color(30),
    onPrimaryContainer = scheme.primaryPalette.color(90),
    secondary = secondaryPalette.color(80),
    onSecondary = secondaryPalette.color(20),
    secondaryContainer = secondaryPalette.color(30),
    onSecondaryContainer = secondaryPalette.color(90),
    tertiaryContainer = scheme.tertiaryPalette.color(30),
    onTertiaryContainer = scheme.tertiaryPalette.color(90),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun Typography.withFamily(family: FontFamily) = copy(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
    displayLargeEmphasized = displayLargeEmphasized.copy(fontFamily = family, fontWeight = FontWeight.Bold),
    displayMediumEmphasized = displayMediumEmphasized.copy(fontFamily = family, fontWeight = FontWeight.Bold),
    displaySmallEmphasized = displaySmallEmphasized.copy(fontFamily = family, fontWeight = FontWeight.Bold),
    headlineLargeEmphasized = headlineLargeEmphasized.copy(fontFamily = family, fontWeight = FontWeight.Bold),
    headlineMediumEmphasized = headlineMediumEmphasized.copy(fontFamily = family, fontWeight = FontWeight.Bold),
    headlineSmallEmphasized = headlineSmallEmphasized.copy(fontFamily = family, fontWeight = FontWeight.Bold),
    titleLargeEmphasized = titleLargeEmphasized.copy(fontFamily = family, fontWeight = FontWeight.Bold),
    titleMediumEmphasized = titleMediumEmphasized.copy(fontFamily = family),
    titleSmallEmphasized = titleSmallEmphasized.copy(fontFamily = family),
    bodyLargeEmphasized = bodyLargeEmphasized.copy(fontFamily = family),
    bodyMediumEmphasized = bodyMediumEmphasized.copy(fontFamily = family),
    bodySmallEmphasized = bodySmallEmphasized.copy(fontFamily = family),
    labelLargeEmphasized = labelLargeEmphasized.copy(fontFamily = family),
    labelMediumEmphasized = labelMediumEmphasized.copy(fontFamily = family),
    labelSmallEmphasized = labelSmallEmphasized.copy(fontFamily = family),
)
