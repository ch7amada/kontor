package kontor.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import kontor.app.generated.resources.Res
import kontor.app.generated.resources.google_sans_flex_bold
import kontor.app.generated.resources.google_sans_flex_medium
import kontor.app.generated.resources.google_sans_flex_regular
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.preloadFont

/** The web fetches the fonts asynchronously; null until all three weights have arrived. */
@OptIn(ExperimentalResourceApi::class)
@Composable
internal actual fun kontorFontFamily(): FontFamily? {
    val regular by preloadFont(Res.font.google_sans_flex_regular, FontWeight.Normal)
    val medium by preloadFont(Res.font.google_sans_flex_medium, FontWeight.Medium)
    val bold by preloadFont(Res.font.google_sans_flex_bold, FontWeight.Bold)
    val fonts = listOfNotNull(regular, medium, bold)
    return remember(fonts) { if (fonts.size == 3) FontFamily(fonts) else null }
}
