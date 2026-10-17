package kontor.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.ktor.client.plugins.ResponseException
import kontor.shared.CacheEntry
import kontor.shared.CacheStore
import kontor.shared.CacheValue
import kontor.shared.Connectivity
import kontor.shared.DataState
import kontor.shared.InMemoryCacheStore
import kontor.shared.cacheKey
import kontor.shared.dataState
import kontor.shared.decodeCacheEntry
import kontor.shared.encodeCacheEntry
import kontor.shared.offlineMarker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/*
 * The client data layer (offline read cache, ticket #13). How a screen uses it:
 *
 *   // read: last successful response is cached per request, and shown as Stale while offline
 *   val txs = rememberResource("api/transactions", ListSerializer(TransactionDto.serializer()), mapOf("month" to "2026-10"))
 *   when (val s = txs.state) { Loading -> ..; Loaded -> s.value; Stale -> s.value + OfflineMarker(s); Unavailable -> .. }
 *
 *   // write: every create/edit/delete button is enabled only while LocalEditsEnabled.current is true,
 *   // and goes through DataLayer.call so a failure takes the app offline; then refreshAll() reloads the screens.
 *   val layer = LocalDataLayer.current
 *   Button(enabled = LocalEditsEnabled.current, onClick = { scope.launch { layer.call { api.save(..) }; layer.refreshAll() } })
 */

/** The layer of the running app; provided by [App]. */
val LocalDataLayer = staticCompositionLocalOf<DataLayer> { error("No DataLayer provided") }

/** False while the server is unreachable. Every create, edit and delete action must be disabled then. */
val LocalEditsEnabled = compositionLocalOf { true }

/** Fetches JSON from the server, caches the last good response per request and tracks whether the server is reachable. */
class DataLayer(
    val api: KontorApi,
    private val serverUrl: String,
    private val store: CacheStore = InMemoryCacheStore(),
    private val clock: Clock = Clock.System,
) {
    private var connectivity by mutableStateOf(Connectivity())

    val online: Boolean get() = connectivity.online

    /** Bumped whenever everything should reload: after the server comes back and after an edit. */
    var generation by mutableIntStateOf(0)
        private set

    fun refreshAll() { generation++ }

    /** Runs a request against the server and feeds the outcome into the online flag. Rethrows failures. */
    suspend fun <T> call(block: suspend () -> T): T = try {
        block().also { report(reachable = true) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // An HTTP error status or a body we cannot read still proves the server answered.
        report(reachable = e is ResponseException || e is SerializationException)
        throw e
    }

    private fun report(reachable: Boolean) {
        val next = if (reachable) connectivity.succeeded() else connectivity.failed()
        if (connectivity.recoveredBy(next)) generation++
        connectivity = next
    }

    /** Pings the server for as long as it runs: detects going offline and, while offline, retries until it is back. */
    suspend fun runConnectivityChecks() {
        while (true) {
            delay(connectivity.nextCheckAfterMillis)
            try {
                call { api.getText("api/status") }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Already recorded by call(); Ktor on wasm reports a failed fetch as a plain kotlin.Error, hence Throwable.
            }
        }
    }

    internal fun key(path: String, query: Map<String, String>) = cacheKey(serverUrl, path, query)

    internal fun <T> cached(key: String, serializer: KSerializer<T>): CacheValue<T>? {
        val entry = decodeCacheEntry(runCatching { store.get(key) }.getOrNull()) ?: return null
        val value = runCatching { json.decodeFromString(serializer, entry.body) }.getOrNull() ?: return null
        return CacheValue(value, entry.savedAt)
    }

    internal fun save(key: String, body: String) {
        // A full or blocked store only costs us the offline copy.
        runCatching { store.put(key, encodeCacheEntry(CacheEntry(body, clock.now()))) }
    }

    internal fun now() = clock.now()
}

private val json = Json { ignoreUnknownKeys = true }

/** One cached read request. Create with [rememberResource]. */
class Resource<T> internal constructor(
    private val layer: DataLayer,
    private val path: String,
    private val query: Map<String, String>,
    private val serializer: KSerializer<T>,
) {
    private var data by mutableStateOf<CacheValue<T>?>(null)
    private var loading by mutableStateOf(true)

    val state: DataState<T> get() = dataState(data, layer.online, loading)

    /** Fetches from the server; on failure falls back to the last cached response. */
    suspend fun refresh() {
        val key = layer.key(path, query)
        loading = true
        try {
            val body = layer.call { layer.api.getText(path, query) }
            val value = json.decodeFromString(serializer, body)
            layer.save(key, body)
            data = CacheValue(value, layer.now())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Throwable, not Exception: a failed fetch on wasm is a kotlin.Error and must not crash the composition.
            if (data == null) data = layer.cached(key, serializer)
        } finally {
            loading = false
        }
    }
}

/** Loads [path] on first use, again whenever the layer says everything should reload. */
@Composable
fun <T> rememberResource(path: String, serializer: KSerializer<T>, query: Map<String, String> = emptyMap()): Resource<T> {
    val layer = LocalDataLayer.current
    val resource = remember(layer, path, query) { Resource(layer, path, query, serializer) }
    LaunchedEffect(resource, layer.generation) { resource.refresh() }
    return resource
}

val <T> DataState<T>.valueOrNull: T?
    get() = when (this) {
        is DataState.Loaded -> value
        is DataState.Stale -> value
        else -> null
    }

/** "Offline – Stand: 14:32" above stale data; draws nothing otherwise. */
@Composable
fun OfflineMarker(state: DataState<*>) {
    if (state !is DataState.Stale) return
    val text = offlineMarker(state.since, Clock.System.now(), TimeZone.currentSystemDefault())
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.tertiaryContainer) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onTertiaryContainer)
        }
    }
}
