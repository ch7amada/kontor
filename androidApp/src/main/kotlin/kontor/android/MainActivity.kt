package kontor.android

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kontor.app.App

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("kontor", Context.MODE_PRIVATE)
        setContent {
            // Asked for on first launch, then remembered. An empty value means "ask again".
            var serverUrl by remember { mutableStateOf(prefs.getString("serverUrl", null)?.takeIf { it.isNotBlank() }) }
            App(serverUrl = serverUrl, onServerUrlChosen = { url ->
                prefs.edit().putString("serverUrl", url).apply()
                serverUrl = url.takeIf { it.isNotBlank() }
            })
        }
    }
}
