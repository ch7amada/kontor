package kontor.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kontor.app.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Transparent system bars with icons following light/dark; the Compose bars pad themselves by the insets.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as KontorApplication
        setContent {
            val container by produceState(app.containerIfReady) {
                if (value == null) value = withContext(Dispatchers.IO) { app.container }
            }
            LaunchedEffect(container) { container?.pullOnAppOpen() }
            App(container)
        }
    }
}
