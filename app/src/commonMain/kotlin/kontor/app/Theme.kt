package kontor.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import kontor.app.generated.resources.Res
import kontor.app.generated.resources.google_sans_flex_bold
import kontor.app.generated.resources.google_sans_flex_medium
import kontor.app.generated.resources.google_sans_flex_regular
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.preloadFont

/** The one fixed seed color (Indigo); both apps derive their whole palette from it. No dynamic color. */
val KontorSeedColor = Color(0xFF4F5BD5)

/**
 * Material 3 Expressive theme following the system light/dark setting (prefers-color-scheme on the web).
 * The palette is the Vibrant style (a saturated indigo with lavender and violet accents) on the 2021 color spec:
 * the 2025 spec's dark scheme pairs light containers with light content colors here, which breaks contrast.
 * All text is set in Google Sans Flex, the Expressive brand face, on both platforms.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun KontorTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colorScheme = remember(darkTheme) {
        dynamicColorScheme(
            seedColor = KontorSeedColor,
            isDark = darkTheme,
            style = PaletteStyle.Vibrant,
            specVersion = ColorSpec.SpecVersion.SPEC_2021,
        )
    }
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        typography = kontorTypography(),
        content = content,
    )
}

/**
 * The type scale in Google Sans Flex: static Latin instances of the weights the scale uses (400, 500, 700), about
 * 55 KB each (`composeResources/font`, OFL in `composeResources/files/licenses`). The web loads resources
 * asynchronously, so until all three are there the default family is used; text never waits for the font.
 */
@OptIn(ExperimentalResourceApi::class)
@Composable
private fun kontorTypography(): Typography {
    val regular by preloadFont(Res.font.google_sans_flex_regular, FontWeight.Normal)
    val medium by preloadFont(Res.font.google_sans_flex_medium, FontWeight.Medium)
    val bold by preloadFont(Res.font.google_sans_flex_bold, FontWeight.Bold)
    val fonts = listOfNotNull(regular, medium, bold)
    return remember(fonts) { if (fonts.size == 3) Typography().withFamily(FontFamily(fonts)) else Typography() }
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
