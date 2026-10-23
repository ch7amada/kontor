package kontor.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import kontor.app.generated.resources.Res
import kontor.app.generated.resources.google_sans_flex_bold
import kontor.app.generated.resources.google_sans_flex_medium
import kontor.app.generated.resources.google_sans_flex_regular
import org.jetbrains.compose.resources.Font

/** Android reads the bundled fonts synchronously, so the family is there from the first frame. */
@Composable
internal actual fun kontorFontFamily(): FontFamily? = FontFamily(
    Font(Res.font.google_sans_flex_regular, FontWeight.Normal),
    Font(Res.font.google_sans_flex_medium, FontWeight.Medium),
    Font(Res.font.google_sans_flex_bold, FontWeight.Bold),
)
