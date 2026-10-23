package kontor.android

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kontor.app.App
import kontor.app.FileCacheStore
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Transparent system bars with icons following light/dark; the Compose bars pad themselves by the insets.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("kontor", Context.MODE_PRIVATE)
        val cacheStore = FileCacheStore(File(filesDir, "cache"))
        setContent {
            // Asked for on first launch, then remembered. An empty value means "ask again".
            var serverUrl by remember { mutableStateOf(prefs.getString("serverUrl", null)?.takeIf { it.isNotBlank() }) }
            App(serverUrl = serverUrl, cacheStore = cacheStore, onServerUrlChosen = { url ->
                prefs.edit().putString("serverUrl", url).apply()
                serverUrl = url.takeIf { it.isNotBlank() }
            })
        }
    }
}
