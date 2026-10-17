package kontor.shared

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Instant

/**
 * The offline read cache keeps the last successful response body of every read request.
 * The key identifies the request: server, path and query, so a different server or filter never
 * shows another request's data.
 */
fun cacheKey(baseUrl: String, path: String, query: Map<String, String> = emptyMap()): String {
    val queryPart = query.entries
        .sortedBy { it.key }
        .joinToString("&") { "${escape(it.key)}=${escape(it.value)}" }
    val base = baseUrl.trim().trimEnd('/')
    val route = path.trim().trimStart('/')
    return "kontor:$base/$route" + if (queryPart.isEmpty()) "" else "?$queryPart"
}

private fun escape(s: String) = s.replace("%", "%25").replace("&", "%26").replace("=", "%3D")

/** A stored response: the raw JSON [body] and when it was received. */
@Serializable
data class CacheEntry(val body: String, val savedAt: Instant)

fun encodeCacheEntry(entry: CacheEntry): String = Json.encodeToString(CacheEntry.serializer(), entry)

/** Null for a missing or unreadable entry; a damaged cache must never break the app. */
fun decodeCacheEntry(stored: String?): CacheEntry? =
    stored?.let { runCatching { Json.decodeFromString(CacheEntry.serializer(), it) }.getOrNull() }

/** Where cache entries live: a file per entry on Android, `localStorage` on the web. */
interface CacheStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
}

class InMemoryCacheStore : CacheStore {
    private val entries = mutableMapOf<String, String>()
    override fun get(key: String): String? = entries[key]
    override fun put(key: String, value: String) { entries[key] = value }
}
