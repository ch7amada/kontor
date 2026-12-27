package kontor.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import kontor.android.KontorContainer

/** The whole app; shows only the themed background while [container] is still opening the database. */
@Composable
fun App(container: KontorContainer?) {
    KontorTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.pageColor) {
            if (container != null) {
                CompositionLocalProvider(LocalKontor provides container) {
                    Shell()
                }
            }
        }
    }
}
