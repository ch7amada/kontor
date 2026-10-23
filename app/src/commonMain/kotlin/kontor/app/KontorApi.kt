package kontor.app

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.HttpRequestPipeline
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kontor.shared.AccountDto
import kontor.shared.ApiError
import kontor.shared.CategoryDto
import kontor.shared.CategoryRequest
import kontor.shared.ConfirmSuggestionRequest
import kontor.shared.CreateTransactionRequest
import kontor.shared.GapDto
import kontor.shared.ImportRuleDto
import kontor.shared.ImportRuleRequest
import kontor.shared.MerchantCategoryRequest
import kontor.shared.OverviewDto
import kontor.shared.PullResultDto
import kontor.shared.ResolveEmailRequest
import kontor.shared.ReviewEmailDto
import kontor.shared.StatusDto
import kontor.shared.TransactionDto
import kontor.shared.UpdateTransactionRequest
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.YearMonth
import kotlinx.serialization.SerializationException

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
    }.also { client ->
        // Ktor on wasm reports a failed fetch (server unreachable) as a plain kotlin.Error. Callers catch
        // Exception, and an Error escaping into a composition kills the whole UI, so make it an Exception.
        client.requestPipeline.intercept(HttpRequestPipeline.Before) {
            try {
                proceed()
            } catch (e: Exception) {
                throw e
            } catch (e: Throwable) {
                throw ServerUnreachableException(e)
            }
        }
    }

    /** Raw JSON of a GET; the offline read cache stores and decodes it (see [DataLayer]). */
    suspend fun getText(path: String, query: Map<String, String> = emptyMap()): String =
        client.get(path.trimStart('/')) { query.forEach { (k, v) -> parameter(k, v) } }.bodyAsText()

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

    /** Gives the Händler's new Umsätze [categoryId] from now on (an existing Händler-Kategorie only). */
    suspend fun changeMerchantCategory(merchant: String, categoryId: Long) {
        client.put("api/merchant-categories") {
            contentType(ContentType.Application.Json)
            setBody(MerchantCategoryRequest(merchant, categoryId))
        }
    }

    /** Forgets the Händler-Kategorie: the Händler's new Umsätze start without a Kategorie. */
    suspend fun removeMerchantCategory(merchant: String) {
        client.delete("api/merchant-categories") { parameter("merchant", merchant) }
    }

    /** The Umsätze with an unconfirmed Vorschlag. */
    suspend fun suggestions(): List<TransactionDto> = client.get("api/suggestions").body()

    /** Confirms a Vorschlag (its own Kategorie) or changes it ([categoryId] differs); either way it becomes the Händler's Kategorie. */
    suspend fun confirmSuggestion(id: Long, categoryId: Long): TransactionDto =
        client.post("api/suggestions/$id/confirm") {
            contentType(ContentType.Application.Json)
            setBody(ConfirmSuggestionRequest(categoryId))
        }.body()

    /** The Übersicht data; [month] null asks for the server's current month. */
    suspend fun overview(month: YearMonth? = null): OverviewDto =
        client.get("api/overview") { if (month != null) parameter("month", month.toString()) }.body()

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

    suspend fun reviewEmails(): List<ReviewEmailDto> = client.get("api/review/emails").body()

    suspend fun resolveEmail(id: Long, request: ResolveEmailRequest): List<TransactionDto> =
        client.post("api/review/emails/$id/transactions") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.body()

    suspend fun dismissEmail(id: Long) {
        client.post("api/review/emails/$id/dismiss")
    }

    /** Pull now ("Jetzt abrufen"). */
    suspend fun pull(): PullResultDto = client.post("api/pull").body()
}

/** The server's own (German) message of a failed request, or null when there is none (e.g. it was not reachable). */
suspend fun serverMessage(e: Throwable): String? =
    (e as? ResponseException)?.let { runCatching { it.response.body<ApiError>().message }.getOrNull() }

/** Whether a failed request still proves the server answered: an HTTP error status, or a body we cannot read. */
fun answeredByServer(e: Throwable): Boolean = e is ResponseException || e is SerializationException

/**
 * Runs a write the owner started (save, delete, confirm, ...) and returns null on success, else the message to show:
 * the server's own message, [SERVER_UNREACHABLE] when it never answered, or [fallback] when it answered without one.
 * Every write path catches through here (and through [DataLayer.call], which takes the app offline at the same moment). It catches
 * Throwable, not Exception: Ktor on wasm reports a failed fetch as a plain kotlin.Error (the [KontorApi] interceptor
 * converts the ones it sees; this is the backstop), and an Error escaping into a composition kills the whole UI.
 * Cancellation is rethrown.
 */
suspend fun writeError(fallback: String, block: suspend () -> Unit): String? = try {
    block()
    null
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    serverMessage(e) ?: if (answeredByServer(e)) fallback else SERVER_UNREACHABLE
}

/** What [writeError] shows when the server never answered (offline, timeout, refused). */
const val SERVER_UNREACHABLE = "Keine Verbindung zum Server. Bitte später erneut versuchen."

/** The fallback of [writeError] for a failed save. */
const val SAVE_FAILED = "Speichern fehlgeschlagen. Server erreichbar?"

/** The request never got an answer from the server (offline, timeout, refused). */
class ServerUnreachableException(cause: Throwable) : Exception(cause.message, cause)

/** `100.64.0.1:8080` becomes `http://100.64.0.1:8080`; a trailing slash is dropped. */
fun normalizeServerUrl(input: String): String {
    val trimmed = input.trim().trimEnd('/')
    return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
}
