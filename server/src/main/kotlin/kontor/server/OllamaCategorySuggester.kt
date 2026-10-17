package kontor.server

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** The versioned prompt file: system prompt, a `---` line, then few-shot examples as `Merchant => Category` lines. */
internal const val SUGGESTER_PROMPT_RESOURCE = "/prompts/category-suggester-v1.txt"

/** The pinned model (ADR-0005): gemma-4-E2B-it, 4-bit. Keep in sync with `docker-compose.yml`. */
const val DEFAULT_OLLAMA_MODEL = "gemma4:e2b-it-q4_K_M"

/**
 * The [CategorySuggester] backed by Ollama's `/api/chat` (ADR-0005).
 *
 * Every request has thinking off (Ollama only enforces the schema without it, ollama#18774), temperature 0, a short
 * keep-alive so the model unloads after a batch, and a schema that allows only the given Category names plus
 * [SUGGESTION_UNKNOWN] (built per call, so renamed or added Categories work at once).
 *
 * Throws [IOException] when Ollama cannot be reached, answers with an error status or answers something unreadable.
 * A readable answer outside the allowed values counts as "unknown".
 */
class OllamaCategorySuggester(
    baseUrl: String,
    private val model: String = DEFAULT_OLLAMA_MODEL,
    private val keepAlive: String = "30s",
    private val requestTimeout: Duration = Duration.ofSeconds(120), // a cold model load on the home server takes a while
) : CategorySuggester {
    private val endpoint = URI.create(baseUrl.trimEnd('/') + "/api/chat")
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private val prompt = loadPrompt()

    override fun suggest(merchant: String, categoryNames: List<String>): String {
        if (categoryNames.isEmpty()) return SUGGESTION_UNKNOWN
        val request = HttpRequest.newBuilder(endpoint)
            .timeout(requestTimeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(chatRequest(merchant, categoryNames).toString()))
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) throw IOException("Ollama answered ${response.statusCode()}: ${response.body().take(300)}")
        val answer = readCategory(response.body())
        return (categoryNames + SUGGESTION_UNKNOWN).firstOrNull { it.equals(answer, ignoreCase = true) } ?: SUGGESTION_UNKNOWN
    }

    private fun chatRequest(merchant: String, categoryNames: List<String>): JsonObject {
        val allowed = categoryNames + SUGGESTION_UNKNOWN
        return buildJsonObject {
            put("model", model)
            put("stream", false)
            put("think", false)
            put("keep_alive", keepAlive)
            put("options", buildJsonObject { put("temperature", 0) })
            put("format", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("category", buildJsonObject {
                        put("type", "string")
                        put("enum", JsonArray(allowed.map { JsonPrimitive(it) }))
                    })
                })
                put("required", buildJsonArray { add(JsonPrimitive("category")) })
                put("additionalProperties", false)
            })
            put("messages", buildJsonArray {
                add(message("system", prompt.system))
                // Only examples whose Category exists now: the model must not be shown a value the schema forbids.
                for ((exampleMerchant, category) in prompt.examples) {
                    val current = allowed.firstOrNull { it.equals(category, ignoreCase = true) } ?: continue
                    add(message("user", exampleMerchant))
                    add(message("assistant", buildJsonObject { put("category", current) }.toString()))
                }
                add(message("user", merchant))
            })
        }
    }

    private fun message(role: String, content: String) = buildJsonObject { put("role", role); put("content", content) }

    private fun readCategory(responseBody: String): String = try {
        val content = Json.parseToJsonElement(responseBody).jsonObject["message"]!!.jsonObject["content"]!!.jsonPrimitive.content
        Json.parseToJsonElement(content).jsonObject["category"]!!.jsonPrimitive.content
    } catch (e: SerializationException) {
        throw IOException("Unreadable answer from Ollama: ${responseBody.take(300)}", e)
    } catch (e: IllegalArgumentException) {
        throw IOException("Unreadable answer from Ollama: ${responseBody.take(300)}", e)
    } catch (e: NullPointerException) {
        throw IOException("Unexpected answer from Ollama: ${responseBody.take(300)}", e)
    }

    private class Prompt(val system: String, val examples: List<Pair<String, String>>)

    private fun loadPrompt(): Prompt {
        val text = OllamaCategorySuggester::class.java.getResourceAsStream(SUGGESTER_PROMPT_RESOURCE)!!.readBytes().decodeToString()
        val (system, examples) = text.split(Regex("(?m)^---\\s*$"), limit = 2).let { it[0].trim() to it.getOrElse(1) { "" } }
        return Prompt(
            system,
            examples.lines().mapNotNull { line ->
                line.split("=>", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() }
            },
        )
    }
}
