package kontor.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kontor.android.KontorContainer
import kontor.core.KontorException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The local Kontor container provided at the root of [App]. */
val LocalKontor = staticCompositionLocalOf<KontorContainer> { error("No KontorContainer provided") }

/**
 * The result of an asynchronous local query. [loading] is true only until the first result; later reloads keep showing
 * the last [value] so screens never flash empty.
 */
data class QueryState<T>(
    val value: T? = null,
    val loading: Boolean = true,
)

/**
 * Loads data from [LocalKontor] on [Dispatchers.IO] whenever [keys] or [KontorContainer.dataVersion] change.
 */
@Composable
fun <T> rememberKontorQuery(vararg keys: Any?, load: suspend KontorContainer.() -> T): QueryState<T> {
    val container = LocalKontor.current
    val version by container.dataVersion.collectAsState()
    var state by remember { mutableStateOf(QueryState<T>(), referentialEqualityPolicy()) }
    LaunchedEffect(container, version, *keys) {
        val current = state
        // Compared off the main thread: an unchanged result keeps the old instance and recomposes nothing.
        state = withContext(Dispatchers.IO) {
            val loaded = QueryState(value = container.load(), loading = false)
            if (loaded == current) current else loaded
        }
    }
    return state
}

/**
 * Runs a local write or Pull action on [Dispatchers.IO] and returns null on success, or the German error message
 * to show to the owner. Always rethrows [CancellationException].
 */
suspend fun runKontorAction(fallback: String = "Speichern fehlgeschlagen.", block: suspend () -> Unit): String? = try {
    withContext(Dispatchers.IO) { block() }
    null
} catch (e: CancellationException) {
    throw e
} catch (e: KontorException) {
    e.message
} catch (e: Exception) {
    e.message?.takeIf { it.isNotBlank() } ?: fallback
}
