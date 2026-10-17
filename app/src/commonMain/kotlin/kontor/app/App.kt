package kontor.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import kontor.shared.CacheStore
import kontor.shared.InMemoryCacheStore

/**
 * @param serverUrl the Kontor server, or null if it still has to be asked for (Android, first launch).
 *   The web app passes its own origin.
 * @param onServerUrlChosen called with the entered URL so the host can remember it; null where the
 *   server URL is fixed (web), which also hides the option to change it.
 * @param cacheStore where the offline read cache lives (a file directory on Android, `localStorage` on the web).
 * @param navigationStyle bottom bar on Android, rail on the web.
 * @param onNavController hands the navigation controller to the host (the web binds it to the browser history).
 */
@Composable
fun App(
    serverUrl: String?,
    onServerUrlChosen: ((String) -> Unit)? = null,
    cacheStore: CacheStore = InMemoryCacheStore(),
    navigationStyle: NavigationStyle = NavigationStyle.Bar,
    onNavController: suspend (NavHostController) -> Unit = {},
) {
    KontorTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            if (serverUrl == null) {
                ServerUrlScreen(onServerUrlChosen ?: {})
            } else {
                val api = remember(serverUrl) { KontorApi(serverUrl) }
                val dataLayer = remember(api) { DataLayer(api, serverUrl, cacheStore) }
                LaunchedEffect(dataLayer) { dataLayer.runConnectivityChecks() }
                CompositionLocalProvider(LocalDataLayer provides dataLayer, LocalEditsEnabled provides dataLayer.online) {
                    Shell(
                        api = api,
                        navigationStyle = navigationStyle,
                        onChangeServer = onServerUrlChosen?.let { choose -> { choose("") } },
                        onNavController = onNavController,
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerUrlScreen(onChosen: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Kontor", style = MaterialTheme.typography.headlineMedium)
        Text("Adresse des Kontor-Servers, z. B. http://100.64.0.1:8080")
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Server-Adresse") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { onChosen(normalizeServerUrl(url)) }, enabled = url.isNotBlank()) { Text("Weiter") }
    }
}
