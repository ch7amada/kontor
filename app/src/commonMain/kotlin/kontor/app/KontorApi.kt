package kontor.app

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kontor.shared.AccountDto
import kontor.shared.CreateTransactionRequest
import kontor.shared.TransactionDto

/** Thin client of the Kontor server API. */
class KontorApi(baseUrl: String) {
    private val client = HttpClient {
        install(ContentNegotiation) { json() }
        expectSuccess = true
        // An unreachable tailnet host must turn into "offline" within seconds, not hang the screen.
        install(HttpTimeout) {
            connectTimeoutMillis = 5_000
            requestTimeoutMillis = 15_000
        }
        defaultRequest { url(normalizeServerUrl(baseUrl) + "/") }
    }

    /** Raw JSON of a GET; the offline read cache stores and decodes it (see [DataLayer]). */
    suspend fun getText(path: String, query: Map<String, String> = emptyMap()): String =
        client.get(path.trimStart('/')) { query.forEach { (k, v) -> parameter(k, v) } }.bodyAsText()

    suspend fun accounts(): List<AccountDto> = client.get("api/accounts").body()

    suspend fun transactions(): List<TransactionDto> = client.get("api/transactions").body()

    suspend fun createTransaction(request: CreateTransactionRequest): TransactionDto =
        client.post("api/transactions") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.body()
}

/** `100.64.0.1:8080` becomes `http://100.64.0.1:8080`; a trailing slash is dropped. */
fun normalizeServerUrl(input: String): String {
    val trimmed = input.trim().trimEnd('/')
    return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
}
