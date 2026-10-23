package kontor.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec

/** The one fixed seed color (Indigo); both apps derive their whole palette from it. No dynamic color. */
val KontorSeedColor = Color(0xFF4F5BD5)

/**
 * Material 3 Expressive theme following the system light/dark setting (prefers-color-scheme on the web).
 * The palette follows the 2025 color spec in the Expressive style, which gives secondary and tertiary their own
 * lively hues next to the indigo primary.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun KontorTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colorScheme = remember(darkTheme) {
        dynamicColorScheme(
            seedColor = KontorSeedColor,
            isDark = darkTheme,
            style = PaletteStyle.Expressive,
            specVersion = ColorSpec.SpecVersion.SPEC_2025,
        )
    }
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
