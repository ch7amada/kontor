package kontor.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import androidx.navigation.ExperimentalBrowserHistoryApi
import androidx.navigation.bindToBrowserNavigation
import kotlinx.browser.window

/**
 * The web app is served by the Kontor server itself, so the API lives on its own origin.
 * Navigation is bound to the browser history, so back/forward and reload keep the destination (hash URLs).
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalBrowserHistoryApi::class)
fun main() {
    ComposeViewport {
        App(
            serverUrl = window.location.origin,
            cacheStore = LocalStorageCacheStore(),
            navigationStyle = NavigationStyle.Rail,
            onNavController = { it.bindToBrowserNavigation() },
        )
    }
}
