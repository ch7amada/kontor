package kontor.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.ktx.DynamicScheme
import com.materialkolor.palettes.TonalPalette
import com.materialkolor.scheme.DynamicScheme
import com.materialkolor.toColorScheme

/** The one fixed seed color (Indigo); both apps derive their whole palette from it. No dynamic color. */
val KontorSeedColor = Color(0xFF4F5BD5)

/** Fill and letter color pairs for avatars, one per palette (primary, secondary, tertiary); see [NameAvatar]. */
val LocalAvatarColors = staticCompositionLocalOf<List<Pair<Color, Color>>> { emptyList() }

/**
 * Material 3 Expressive theme following the system light/dark setting (prefers-color-scheme on the web).
 * The palette is the 2025 color spec in the Expressive style: indigo primary, lavender and lime accents.
 * All text is set in Google Sans Flex, the Expressive brand face, on both platforms.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun KontorTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val scheme = remember(darkTheme) {
        DynamicScheme(KontorSeedColor, darkTheme, style = PaletteStyle.Expressive, specVersion = ColorSpec.SpecVersion.SPEC_2025)
    }
    // In dark, the Expressive secondary (olive) reads muddy on controls; they take the calm indigo secondary of the
    // TonalSpot style instead, and lime-olive stays with tertiary for highlights. Light keeps the Expressive secondary.
    val secondaryPalette = remember(scheme) {
        if (darkTheme) {
            DynamicScheme(KontorSeedColor, true, style = PaletteStyle.TonalSpot, specVersion = ColorSpec.SpecVersion.SPEC_2025).secondaryPalette
        } else {
            scheme.secondaryPalette
        }
    }
    val colorScheme = remember(scheme) {
        scheme.toColorScheme().let { if (darkTheme) it.withReadableDarkContainers(scheme, secondaryPalette) else it }
    }
    val avatarColors = remember(scheme) { avatarColors(scheme, secondaryPalette, darkTheme) }
    CompositionLocalProvider(LocalAvatarColors provides avatarColors) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            typography = kontorTypography(),
            content = content,
        )
    }
}

private fun TonalPalette.color(tone: Int) = Color(tone(tone))

/**
 * In this seed's dark scheme the 2025 spec makes primary and tertiary containers light with light content, and the
 * secondary container near-black olive. These become tone 30 containers with tone 90 content (a deep indigo, a
 * lavender-grey indigo from [secondaryPalette] and a lime-olive, each above 7:1), as the 2021 spec does; secondary
 * itself moves to [secondaryPalette] too.
 */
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

/**
 * Avatars sit on surfaceContainer rows, where the light secondary and tertiary containers vanish (about 1:1). They get
 * tone 80 fills with tone 20 letters in light, tone 30 with tone 90 in dark: above 7:1 for the letter, and about 1.5:1
 * (light) or 1.9:1 (dark) against the row.
 */
private fun avatarColors(scheme: DynamicScheme, secondaryPalette: TonalPalette, dark: Boolean): List<Pair<Color, Color>> {
    val (fill, letter) = if (dark) 30 to 90 else 80 to 20
    return listOf(scheme.primaryPalette, secondaryPalette, scheme.tertiaryPalette).map { it.color(fill) to it.color(letter) }
}

/**
 * The type scale in Google Sans Flex: static Latin instances of the weights the scale uses (400, 500, 700), about
 * 55 KB each (`composeResources/font`, OFL in `composeResources/files/licenses`). Until [kontorFontFamily] has the
 * family (the web loads it asynchronously), the default family is used; text never waits for the font.
 */
@Composable
private fun kontorTypography(): Typography {
    val family = kontorFontFamily()
    return remember(family) { family?.let { Typography().withFamily(it) } ?: Typography() }
}

/** Google Sans Flex in its three weights, or null while it is still loading. */
@Composable
internal expect fun kontorFontFamily(): FontFamily?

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
    displayLargeEmphasized = displayLargeEmphasized.copy(fontFamily = family),
    displayMediumEmphasized = displayMediumEmphasized.copy(fontFamily = family),
    displaySmallEmphasized = displaySmallEmphasized.copy(fontFamily = family),
    headlineLargeEmphasized = headlineLargeEmphasized.copy(fontFamily = family),
    headlineMediumEmphasized = headlineMediumEmphasized.copy(fontFamily = family),
    headlineSmallEmphasized = headlineSmallEmphasized.copy(fontFamily = family),
    titleLargeEmphasized = titleLargeEmphasized.copy(fontFamily = family),
    titleMediumEmphasized = titleMediumEmphasized.copy(fontFamily = family),
    titleSmallEmphasized = titleSmallEmphasized.copy(fontFamily = family),
    bodyLargeEmphasized = bodyLargeEmphasized.copy(fontFamily = family),
    bodyMediumEmphasized = bodyMediumEmphasized.copy(fontFamily = family),
    bodySmallEmphasized = bodySmallEmphasized.copy(fontFamily = family),
    labelLargeEmphasized = labelLargeEmphasized.copy(fontFamily = family),
    labelMediumEmphasized = labelMediumEmphasized.copy(fontFamily = family),
    labelSmallEmphasized = labelSmallEmphasized.copy(fontFamily = family),
)
