package kontor.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import kontor.android.KontorContainer

@Composable
fun App(container: KontorContainer) {
    KontorTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.pageColor) {
            CompositionLocalProvider(LocalKontor provides container) {
                Shell()
            }
        }
    }
}
