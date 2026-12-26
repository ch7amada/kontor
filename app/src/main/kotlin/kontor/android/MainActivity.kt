package kontor.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import kontor.app.App

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Transparent system bars with icons following light/dark; the Compose bars pad themselves by the insets.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as KontorApplication).container
        setContent {
            LaunchedEffect(container) {
                container.pullOnAppOpen()
            }
            App(container)
        }
    }
}
