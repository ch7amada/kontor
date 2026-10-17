package kontor.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class OfflineCacheTest {
    @Test
    fun sameRequestGivesSameKeyRegardlessOfQueryOrderAndSlashes() {
        val a = cacheKey("http://host:8080/", "/api/transactions", mapOf("month" to "2026-10", "account" to "1"))
        val b = cacheKey("http://host:8080", "api/transactions", mapOf("account" to "1", "month" to "2026-10"))
        assertEquals(a, b)
    }

    @Test
    fun differentServerPathOrQueryGiveDifferentKeys() {
        val base = cacheKey("http://a:1", "api/transactions", mapOf("month" to "2026-10"))
        assertNotEquals(base, cacheKey("http://b:1", "api/transactions", mapOf("month" to "2026-10")))
        assertNotEquals(base, cacheKey("http://a:1", "api/accounts", mapOf("month" to "2026-10")))
        assertNotEquals(base, cacheKey("http://a:1", "api/transactions", mapOf("month" to "2026-09")))
        assertNotEquals(base, cacheKey("http://a:1", "api/transactions"))
    }

    @Test
    fun queryValuesCannotImpersonateOtherRequests() {
        val one = cacheKey("http://a:1", "api/x", mapOf("q" to "a&b=c"))
        val two = cacheKey("http://a:1", "api/x", mapOf("q" to "a", "b" to "c"))
        assertNotEquals(one, two)
    }

    @Test
    fun envelopeRoundTripsBodyAndTimestamp() {
        val at = Instant.fromEpochSeconds(1_760_000_000)
        val stored = encodeCacheEntry(CacheEntry("""[{"id":1}]""", at))
        assertEquals(CacheEntry("""[{"id":1}]""", at), decodeCacheEntry(stored))
    }

    @Test
    fun unreadableStoredEntryIsTreatedAsMissing() {
        assertNull(decodeCacheEntry("not json"))
        assertNull(decodeCacheEntry(null))
    }

    @Test
    fun inMemoryStoreReturnsWhatWasPut() {
        val store = InMemoryCacheStore()
        assertNull(store.get("k"))
        store.put("k", "v")
        assertEquals("v", store.get("k"))
    }
}
