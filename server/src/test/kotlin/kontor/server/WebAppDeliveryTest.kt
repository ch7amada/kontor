package kontor.server

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How the bundled web app is served, against the small stand-in bundle in `src/test/resources/web` (the real one is only
 * on the classpath with -PbundleWeb): the .gz copy when the browser accepts gzip, content-hashed assets cached for good,
 * everything else fetched again on every visit.
 */
class WebAppDeliveryTest {
    private val hashed = "0123456789abcdef0123.wasm"

    private suspend fun TestKontor.fetch(path: String, gzip: Boolean = true): HttpResponse =
        client.get(path) { if (gzip) header(HttpHeaders.AcceptEncoding, "gzip, deflate, br, zstd") }

    private fun resource(name: String) = WebAppDeliveryTest::class.java.getResource("/web/$name")!!.readBytes()

    private suspend fun HttpResponse.gunzipped() = GZIPInputStream(bodyAsBytes().inputStream()).use { it.readBytes() }

    @Test
    fun aHashedAssetIsServedGzippedAndCachedForAYear() = kontorTest {
        val response = fetch("/$hashed")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("gzip", response.headers[HttpHeaders.ContentEncoding])
        // Browsers compile wasm while it streams in only when it is served as application/wasm.
        assertEquals(ContentType("application", "wasm"), response.contentType()?.withoutParameters())
        assertEquals("public, max-age=31536000, immutable", response.headers[HttpHeaders.CacheControl])
        assertTrue(response.headers[HttpHeaders.Vary].orEmpty().contains(HttpHeaders.AcceptEncoding))
        assertContentEquals(resource(hashed), response.gunzipped())
    }

    @Test
    fun aBrowserWithoutGzipGetsTheAssetAsIs() = kontorTest {
        val response = fetch("/$hashed", gzip = false)

        assertNull(response.headers[HttpHeaders.ContentEncoding])
        assertEquals("public, max-age=31536000, immutable", response.headers[HttpHeaders.CacheControl])
        assertContentEquals(resource(hashed), response.bodyAsBytes())
    }

    @Test
    fun kontorJsIsServedGzippedButFetchedAgainOnEveryVisit() = kontorTest {
        val response = fetch("/kontor.js")

        assertEquals("gzip", response.headers[HttpHeaders.ContentEncoding])
        assertEquals("no-cache", response.headers[HttpHeaders.CacheControl])
        assertContentEquals(resource("kontor.js"), response.gunzipped())
    }

    @Test
    fun indexHtmlIsFetchedAgainOnEveryVisit() = kontorTest {
        val response = fetch("/")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.Text.Html, response.contentType()?.withoutParameters())
        assertEquals("no-cache", response.headers[HttpHeaders.CacheControl])
        assertContentEquals(resource("index.html"), response.gunzipped())
        // A fixed jar timestamp would make a changed file look unchanged, so no validator is sent.
        assertNull(response.headers[HttpHeaders.LastModified])
    }

    @Test
    fun apiResponsesAreNeitherCompressedNorGivenCacheHeaders() = kontorTest {
        val response = fetch("/api/categories")

        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.headers[HttpHeaders.ContentEncoding])
        assertNull(response.headers[HttpHeaders.CacheControl])
    }
}
