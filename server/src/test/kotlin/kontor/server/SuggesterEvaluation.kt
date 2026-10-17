package kontor.server

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.system.exitProcess

/**
 * Opt-in evaluation of the real Category Suggester: `./gradlew :server:evalSuggester` with KONTOR_OLLAMA_URL pointing at a
 * running Ollama (and optionally KONTOR_OLLAMA_MODEL). Sends every Merchant of `eval/merchants.tsv` and prints the
 * accuracy and the misses. It is not a test: `:server:test` never runs it and needs no Ollama.
 */
fun main() {
    val url = System.getenv("KONTOR_OLLAMA_URL")?.takeIf { it.isNotBlank() }
        ?: fail("KONTOR_OLLAMA_URL is not set. Point it at a running Ollama, e.g. KONTOR_OLLAMA_URL=http://localhost:11434 ./gradlew :server:evalSuggester")
    val model = System.getenv("KONTOR_OLLAMA_MODEL")?.takeIf { it.isNotBlank() } ?: DEFAULT_OLLAMA_MODEL
    requireModel(url, model)

    val cases = SUGGESTER_EVALUATION_RESOURCE.let { name ->
        object {}.javaClass.getResourceAsStream(name)!!.readBytes().decodeToString().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line -> line.split('\t').let { it[0] to it[1].trim() } }
    }
    val categories = listOf("Lebensmittel", "Restaurant", "Transport", "Shopping", "Abos", "Wohnen", "Gesundheit", "Einkommen", "Sonstiges")
    val suggester = OllamaCategorySuggester(url, model)

    println("Evaluating ${cases.size} Merchants against $url with $model ...")
    val misses = mutableListOf<String>()
    val started = System.nanoTime()
    for ((merchant, expected) in cases) {
        val answer = try {
            suggester.suggest(merchant, categories)
        } catch (e: Exception) {
            "ERROR (${e.message})"
        }
        if (answer == expected) println("  ok    $merchant -> $answer") else {
            println("  MISS  $merchant -> $answer (expected $expected)")
            misses += "$merchant: got $answer, expected $expected"
        }
    }
    val seconds = (System.nanoTime() - started) / 1_000_000_000.0
    val correct = cases.size - misses.size
    println()
    println("Accuracy: $correct/${cases.size} = ${"%.1f".format(100.0 * correct / cases.size)} % in ${"%.0f".format(seconds)} s")
    if (misses.isNotEmpty()) {
        println("Misses:")
        misses.forEach { println("  $it") }
    }
}

private const val SUGGESTER_EVALUATION_RESOURCE = "/eval/merchants.tsv"

private fun fail(message: String): Nothing {
    System.err.println("evalSuggester: $message")
    exitProcess(1)
}

/** Fails fast with a clear message when Ollama is unreachable or the model is not pulled. */
private fun requireModel(url: String, model: String) {
    val request = HttpRequest.newBuilder(URI.create(url.trimEnd('/') + "/api/tags")).timeout(Duration.ofSeconds(10)).build()
    val response = try {
        HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    } catch (e: Exception) {
        fail("cannot reach Ollama at $url (${e.javaClass.simpleName}: ${e.message}). Start it and set KONTOR_OLLAMA_URL; nothing was evaluated.")
    }
    if (response.statusCode() != 200) fail("Ollama at $url answered ${response.statusCode()} for /api/tags; nothing was evaluated.")
    if ("\"$model\"" !in response.body()) fail("Ollama at $url does not have the model $model. Pull it first: ollama pull $model")
}
