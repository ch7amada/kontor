package kontor.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
 * @param onNavController hands the navigation controller to the host (the web binds it to the browser history).
 */
@Composable
fun App(
    serverUrl: String?,
    onServerUrlChosen: ((String) -> Unit)? = null,
    cacheStore: CacheStore = InMemoryCacheStore(),
    onNavController: suspend (NavHostController) -> Unit = {},
) {
    KontorTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            // The address in use when the owner chose to change it: prefilled, and what "Abbrechen" goes back to.
            var previousUrl by rememberSaveable { mutableStateOf<String?>(null) }
            if (serverUrl == null) {
                ServerUrlScreen(previousUrl, onServerUrlChosen ?: {})
            } else {
                val api = remember(serverUrl) { KontorApi(serverUrl) }
                val dataLayer = remember(api) { DataLayer(api, serverUrl, cacheStore) }
                LaunchedEffect(dataLayer) { dataLayer.runConnectivityChecks() }
                CompositionLocalProvider(LocalDataLayer provides dataLayer, LocalEditsEnabled provides dataLayer.online) {
                    Shell(
                        api = api,
                        serverUrl = serverUrl,
                        onChangeServer = onServerUrlChosen?.let { choose -> { previousUrl = serverUrl; choose("") } },
                        onNavController = onNavController,
                    )
                }
            }
        }
    }
}

/**
 * Where the Kontor server lives: asked on the first launch on Android, and again from "Server-Adresse ändern"
 * ([previous] is then the address in use, which Abbrechen and Back return to).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun ServerUrlScreen(previous: String?, onChosen: (String) -> Unit) {
    var url by rememberSaveable { mutableStateOf(previous ?: "") }
    fun submit() {
        if (url.isNotBlank()) onChosen(normalizeServerUrl(url))
    }
    BackHandler(enabled = previous != null) { previous?.let(onChosen) }

    // While the keyboard is open, keep the field and "Weiter" above it rather than just the field.
    val actions = remember { BringIntoViewRequester() }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(imeBottom) { if (imeBottom > 0) actions.bringIntoView() }

    // Scrolls once the keyboard leaves too little room; centered while everything fits.
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                KontorBrand(showName = false, size = 112.dp)
                Text(
                    if (previous == null) "Willkommen bei Kontor" else "Server-Adresse ändern",
                    style = MaterialTheme.typography.headlineMediumEmphasized,
                    textAlign = TextAlign.Center,
                )
                Text(
                    "Gib die Adresse deines Kontor-Servers ein, z. B. http://100.64.0.1:8080",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Column(
                    Modifier.fillMaxWidth().bringIntoViewRequester(actions),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Server-Adresse") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.large,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { submit() }),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    Button(
                        onClick = ::submit,
                        enabled = url.isNotBlank(),
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().height(ButtonDefaults.MediumContainerHeight),
                        contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
                    ) {
                        Text("Weiter", style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight))
                    }
                    if (previous != null) {
                        TextButton(onClick = { onChosen(previous) }, shapes = ButtonDefaults.shapes()) { Text("Abbrechen") }
                    }
                }
            }
        }
    }
}
