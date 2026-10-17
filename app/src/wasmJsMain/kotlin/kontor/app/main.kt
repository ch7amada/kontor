package kontor.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.window

/** The web app is served by the Kontor server itself, so the API lives on its own origin. */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport { App(serverUrl = window.location.origin) }
}
