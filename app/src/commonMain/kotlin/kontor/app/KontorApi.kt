package kontor.app

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kontor.shared.AccountDto
import kontor.shared.ApiError
import kontor.shared.CategoryDto
import kontor.shared.CategoryRequest
import kontor.shared.CreateTransactionRequest
import kontor.shared.GapDto
import kontor.shared.ImportRuleDto
import kontor.shared.ImportRuleRequest
import kontor.shared.OverviewDto
import kontor.shared.PullResultDto
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest

/** Thin client of the Kontor server API. */
class KontorApi(baseUrl: String) {
    private val client = HttpClient {
        install(ContentNegotiation) { json() }
        expectSuccess = true
        defaultRequest { url(normalizeServerUrl(baseUrl) + "/") }
    }

    suspend fun accounts(): List<AccountDto> = client.get("api/accounts").body()

    /** The Umsätze, newest first; the filters AND-combine, [query] searches Händler and Notiz. */
    suspend fun transactions(
        month: String? = null,
        categoryId: Long? = null,
        accountId: Long? = null,
        query: String? = null,
    ): List<TransactionDto> = client.get("api/transactions") {
        month?.let { parameter("month", it) }
        categoryId?.let { parameter("categoryId", it) }
        accountId?.let { parameter("accountId", it) }
        query?.trim()?.takeIf { it.isNotEmpty() }?.let { parameter("q", it) }
    }.body()

    /** Deletes the Umsatz permanently. */
    suspend fun deleteTransaction(id: Long) {
        client.delete("api/transactions/$id")
    }

    suspend fun createTransaction(request: CreateTransactionRequest): TransactionDto =
        client.post("api/transactions") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.body()

    suspend fun updateTransaction(id: Long, request: UpdateTransactionRequest): TransactionDto =
        client.put("api/transactions/$id") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.body()

    suspend fun categories(): List<CategoryDto> = client.get("api/categories").body()

    suspend fun createCategory(name: String): CategoryDto =
        client.post("api/categories") {
            contentType(ContentType.Application.Json)
            setBody(CategoryRequest(name))
        }.body()

    suspend fun renameCategory(id: Long, name: String): CategoryDto =
        client.put("api/categories/$id") {
            contentType(ContentType.Application.Json)
            setBody(CategoryRequest(name))
        }.body()

    suspend fun deleteCategory(id: Long) {
        client.delete("api/categories/$id")
    }

    suspend fun overview(): OverviewDto = client.get("api/overview").body()

    /** Marks a Lücke "zur Kenntnis genommen". */
    suspend fun acknowledgeGap(id: Long): GapDto = client.post("api/gaps/$id/acknowledge").body()

    suspend fun status(): StatusDto = client.get("api/status").body()

    suspend fun importRules(): List<ImportRuleDto> = client.get("api/import-rules").body()

    suspend fun createImportRule(request: ImportRuleRequest): ImportRuleDto =
        client.post("api/import-rules") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.body()

    suspend fun updateImportRule(id: Long, request: ImportRuleRequest): ImportRuleDto =
        client.put("api/import-rules/$id") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.body()

    suspend fun deleteImportRule(id: Long) {
        client.delete("api/import-rules/$id")
    }

    /** Pull now ("Jetzt abrufen"). */
    suspend fun pull(): PullResultDto = client.post("api/pull").body()
}

/** The server's own (German) message of a failed request, or null when there is none (e.g. it was not reachable). */
suspend fun serverMessage(e: Exception): String? =
    (e as? ResponseException)?.let { runCatching { it.response.body<ApiError>().message }.getOrNull() }

/** `100.64.0.1:8080` becomes `http://100.64.0.1:8080`; a trailing slash is dropped. */
fun normalizeServerUrl(input: String): String {
    val trimmed = input.trim().trimEnd('/')
    return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
}
