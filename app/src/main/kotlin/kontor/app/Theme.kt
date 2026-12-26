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

/** Fill and letter color pairs for avatars, one per palette (primary, secondary, tertiary); see [NameAvatar]. */
val LocalAvatarColors = staticCompositionLocalOf<List<Pair<Color, Color>>> { emptyList() }

private val GoogleSansFlex = FontFamily(
    Font(R.font.google_sans_flex_regular, FontWeight.Normal),
    Font(R.font.google_sans_flex_medium, FontWeight.Medium),
    Font(R.font.google_sans_flex_bold, FontWeight.Bold),
)

/**
 * Material 3 Expressive theme following the system light/dark setting.
 * The palette is the 2025 color spec in the Expressive style: indigo primary, lavender and lime accents.
 * All text is set in Google Sans Flex, the Expressive brand face.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun KontorTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val scheme = remember(darkTheme) {
        DynamicScheme(KontorSeedColor, darkTheme, style = PaletteStyle.Expressive, specVersion = ColorSpec.SpecVersion.SPEC_2025)
    }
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
    val typography = remember { Typography().withFamily(GoogleSansFlex) }
    CompositionLocalProvider(LocalAvatarColors provides avatarColors) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            typography = typography,
            content = content,
        )
    }
}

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

private fun avatarColors(scheme: DynamicScheme, secondaryPalette: TonalPalette, dark: Boolean): List<Pair<Color, Color>> {
    val (fill, letter) = if (dark) 30 to 90 else 80 to 20
    return listOf(scheme.primaryPalette, secondaryPalette, scheme.tertiaryPalette).map { it.color(fill) to it.color(letter) }
}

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
