package kontor.server

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The Ollama adapter against an in-process fake of Ollama's `/api/chat` (no real Ollama, no model). What the real model
 * answers is only covered by the opt-in `:server:evalSuggester`.
 */
class OllamaCategorySuggesterTest {
    private val categories = listOf("Lebensmittel", "Restaurant", "Transport", "Shopping", "Abos", "Wohnen", "Gesundheit", "Einkommen", "Sonstiges")

    private val requests = CopyOnWriteArrayList<JsonObject>()
    private val paths = CopyOnWriteArrayList<String>()
    private var status = 200
    private var body: (JsonObject) -> String = { chatAnswer("""{"category":"Lebensmittel"}""") }
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            paths += exchange.requestURI.path
            val request = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
            requests += request
            val answer = body(request).toByteArray()
            exchange.sendResponseHeaders(status, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}"

    private fun suggester(baseUrl: String = url) = OllamaCategorySuggester(baseUrl, model = "test-model:1b")

    @AfterTest
    fun stop() = server.stop(0)

    private fun chatAnswer(content: String) =
        buildJsonObject {
            put("model", "test-model:1b")
            put("message", buildJsonObject { put("role", "assistant"); put("content", content) })
            put("done", true)
        }.toString()

    @Test
    fun `sends a non-streaming chat request with thinking off, temperature 0 and a short keep-alive`() {
        suggester().suggest("Netto Mar.", categories)

        assertEquals(listOf("/api/chat"), paths)
        val request = requests.single()
        assertEquals("test-model:1b", request["model"]!!.jsonPrimitive.content)
        assertEquals(false, request["stream"]!!.jsonPrimitive.boolean)
        assertEquals(false, request["think"]!!.jsonPrimitive.boolean)
        assertEquals("30s", request["keep_alive"]!!.jsonPrimitive.content)
        assertEquals(0.0, request["options"]!!.jsonObject["temperature"]!!.jsonPrimitive.double)
    }

    @Test
    fun `limits the answer by schema to the given Categories plus unknown`() {
        suggester().suggest("Netto Mar.", listOf("Lebensmittel", "Haustier"))

        val schema = requests.single()["format"]!!.jsonObject
        assertEquals("object", schema["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("category"), schema["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        val allowed = schema["properties"]!!.jsonObject["category"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("Lebensmittel", "Haustier", "unknown"), allowed)
    }

    @Test
    fun `the schema follows the current Categories on every call`() {
        val suggester = suggester()
        suggester.suggest("Netto Mar.", listOf("Lebensmittel"))
        suggester.suggest("Netto Mar.", listOf("Essen", "Reisen"))

        val enums = requests.map { it["format"]!!.jsonObject["properties"]!!.jsonObject["category"]!!.jsonObject["enum"]!!.jsonArray.map { e -> e.jsonPrimitive.content } }
        assertEquals(listOf(listOf("Lebensmittel", "unknown"), listOf("Essen", "Reisen", "unknown")), enums)
    }

    @Test
    fun `sends the system prompt, then the Merchant as the last user message`() {
        suggester().suggest("Netto Mar.", categories)

        val messages = requests.single()["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals("system", messages.first()["role"]!!.jsonPrimitive.content)
        assertTrue(messages.first()["content"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals("user", messages.last()["role"]!!.jsonPrimitive.content)
        assertEquals("Netto Mar.", messages.last()["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `few-shot examples are alternating user and assistant messages and only name current Categories`() {
        suggester().suggest("Edeka", listOf("Lebensmittel", "Abos"))

        val shots = requests.single()["messages"]!!.jsonArray.map { it.jsonObject }.drop(1).dropLast(1)
        assertTrue(shots.isNotEmpty(), "expected few-shot examples")
        assertEquals(List(shots.size) { if (it % 2 == 0) "user" else "assistant" }, shots.map { it["role"]!!.jsonPrimitive.content })
        val answers = shots.filter { it["role"]!!.jsonPrimitive.content == "assistant" }
            .map { Json.parseToJsonElement(it["content"]!!.jsonPrimitive.content).jsonObject["category"]!!.jsonPrimitive.content }
        assertTrue(answers.isNotEmpty() && answers.all { it in listOf("Lebensmittel", "Abos", "unknown") }, "examples name $answers")
        val merchants = shots.filter { it["role"]!!.jsonPrimitive.content == "user" }.map { it["content"]!!.jsonPrimitive.content }
        assertTrue("Netto Mar." in merchants && "Netflix.com" in merchants, "examples were $merchants")
    }

    @Test
    fun `without any Category it answers unknown without calling Ollama`() {
        assertEquals(SUGGESTION_UNKNOWN, suggester().suggest("Netto Mar.", emptyList()))
        assertEquals(emptyList(), requests.toList())
    }

    @Test
    fun `returns the Category from the answer`() {
        body = { chatAnswer("""{"category":"Abos"}""") }
        assertEquals("Abos", suggester().suggest("Netflix.com", categories))
    }

    @Test
    fun `returns the Category name in its own spelling when the model changes the case`() {
        body = { chatAnswer("""{"category":"abos"}""") }
        assertEquals("Abos", suggester().suggest("Netflix.com", categories))
    }

    @Test
    fun `an unknown answer is passed on`() {
        body = { chatAnswer("""{"category":"unknown"}""") }
        assertEquals(SUGGESTION_UNKNOWN, suggester().suggest("XY 4711", categories))
    }

    @Test
    fun `an answer outside the allowed values counts as unknown`() {
        body = { chatAnswer("""{"category":"Haustier"}""") }
        assertEquals(SUGGESTION_UNKNOWN, suggester().suggest("Fressnapf", categories))
    }

    @Test
    fun `fails when Ollama answers with an error status`() {
        status = 404
        body = { """{"error":"model 'test-model:1b' not found"}""" }
        val e = assertFailsWith<IOException> { suggester().suggest("Netto Mar.", categories) }
        assertTrue("404" in e.message!! && "not found" in e.message!!, e.message)
    }

    @Test
    fun `fails when the answer is not JSON`() {
        body = { "<html>oops</html>" }
        assertFailsWith<IOException> { suggester().suggest("Netto Mar.", categories) }
    }

    @Test
    fun `fails when the answer content is not the expected JSON`() {
        body = { chatAnswer("Lebensmittel") }
        assertFailsWith<IOException> { suggester().suggest("Netto Mar.", categories) }
        body = { chatAnswer("""{"kategorie":"Lebensmittel"}""") }
        assertFailsWith<IOException> { suggester().suggest("Netto Mar.", categories) }
    }

    @Test
    fun `fails when Ollama is unreachable`() {
        val closedPort = server.address.port.also { server.stop(0) }
        assertFailsWith<IOException> { suggester("http://127.0.0.1:$closedPort").suggest("Netto Mar.", categories) }
    }
}
