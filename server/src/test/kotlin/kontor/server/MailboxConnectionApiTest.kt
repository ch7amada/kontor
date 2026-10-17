package kontor.server

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import jakarta.mail.Flags
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kontor.shared.AccountDto
import kontor.shared.ImportRuleRequest
import kontor.shared.PullResultDto
import kontor.shared.SelectorType
import kontor.shared.StatusDto
import kotlinx.datetime.LocalDate
import java.io.ByteArrayInputStream
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Date
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The Mailbox connection check in `GET /api/status`, and that Mailbox credentials never reach an API response. */
class MailboxConnectionApiTest {
    private suspend fun TestKontor.status(): StatusDto = client.get("/api/status").body()

    @Test
    fun statusReportsAWorkingConnection() = kontorTest {
        assertEquals(true, status().mailboxConnection?.ok)
        assertNull(status().mailboxConnection?.error)
    }

    @Test
    fun statusReportsAConnectionErrorWithAMessageAndRecovers() = kontorTest {
        mailbox.failure = IllegalStateException("Authentication failed")
        clock.now = clock.now + 40.seconds

        val broken = status().mailboxConnection
        assertEquals(false, broken?.ok)
        assertEquals("Postfach nicht erreichbar: Authentication failed", broken?.error)

        mailbox.failure = null
        clock.now = clock.now + 40.seconds
        assertEquals(true, status().mailboxConnection?.ok)
    }

    @Test
    fun theConnectionIsNotCheckedOnEveryStatusRequest() = kontorTest {
        assertEquals(true, status().mailboxConnection?.ok)
        mailbox.failure = IllegalStateException("down")

        assertEquals(true, status().mailboxConnection?.ok) // within 30 s, the earlier result stands
        clock.now = clock.now + 31.seconds
        assertEquals(false, status().mailboxConnection?.ok)
    }

    @Test
    fun noConnectionIsReportedWhileNoMailboxIsConfigured() {
        val dbFile = Files.createTempFile("kontor-test", ".db")
        try {
            testApplication {
                application { kontorModule(openDatabase(dbFile.toString())) }
                val client = createClient { install(ContentNegotiation) { json() } }
                assertNull(client.get("/api/status").body<StatusDto>().mailboxConnection)
            }
        } finally {
            Files.deleteIfExists(dbFile)
        }
    }

    // --- the real adapter, end to end over HTTP against GreenMail ----------------------------------------------

    private val login = "owner@example.net"
    private val secret = "s3cret-app-pw-xyz"

    private fun withGreenMail(block: (port: Int, greenMail: GreenMail) -> Unit) {
        val port = ServerSocket(0).use { it.localPort }
        val greenMail = GreenMail(ServerSetup(port, "127.0.0.1", ServerSetup.PROTOCOL_IMAP))
        greenMail.start()
        greenMail.setUser(login, login, secret)
        try {
            block(port, greenMail)
        } finally {
            greenMail.stop()
        }
    }

    private fun imapConfig(port: Int, password: String) =
        ImapConfig(host = "127.0.0.1", port = port, user = login, password = password, ssl = false)

    private fun realMailboxServer(config: ImapConfig, block: suspend io.ktor.client.HttpClient.() -> Unit) {
        val dbFile = Files.createTempFile("kontor-test", ".db")
        try {
            testApplication {
                application { kontorModule(openDatabase(dbFile.toString()), mailbox = ImapMailbox(config)) }
                createClient { install(ContentNegotiation) { json() } }.block()
            }
        } finally {
            Files.deleteIfExists(dbFile)
        }
    }

    @Test
    fun aWrongPasswordShowsAsAConnectionErrorWithoutLeakingCredentials() = withGreenMail { port, _ ->
        val wrong = "wrong-pw-0000"
        realMailboxServer(imapConfig(port, wrong)) {
            val statusText = get("/api/status").bodyAsText()
            val status = get("/api/status").body<StatusDto>()
            val pullText = post("/api/pull").bodyAsText()

            assertEquals(false, status.mailboxConnection?.ok)
            assertTrue(status.mailboxConnection?.error.orEmpty().startsWith("Postfach nicht erreichbar"), statusText)
            for (text in listOf(statusText, pullText)) {
                assertTrue(wrong !in text, text)
                assertTrue(secret !in text, text)
            }
        }
    }

    @Test
    fun aRealPullFromImapImportsTheEmailAndLabelsIt() = withGreenMail { port, greenMail ->
        val user = greenMail.userManager.getUserByEmail(login)
        val raw = "Authentication-Results: mx.google.com; dkim=pass header.i=@sparkasse.de header.s=s1\r\n" +
            ImapMailbox::class.java.getResourceAsStream("/emails/netto-single.eml")!!.readBytes().toString(Charsets.UTF_8).replace("\n", "\r\n")
        val manager = greenMail.managers.imapHostManager
        val folder = manager.createMailbox(user, "Sparkasse")
        folder.appendMessage(
            MimeMessage(Session.getInstance(Properties()), ByteArrayInputStream(raw.toByteArray())),
            Flags(),
            Date.from(java.time.Instant.parse("2026-03-13T09:15:00Z")),
        )

        realMailboxServer(imapConfig(port, secret)) {
            val giro = get("/api/accounts").body<List<AccountDto>>().single { it.name == "Giro" }
            post("/api/import-rules") {
                contentType(ContentType.Application.Json)
                setBody(ImportRuleRequest(SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)))
            }

            assertEquals(true, get("/api/status").body<StatusDto>().mailboxConnection?.ok)
            val result = post("/api/pull").body<PullResultDto>()

            assertEquals(PullResultDto(newEmails = 1, transactions = 1), result)
            assertEquals(1, manager.getFolder(user, IMPORTED_LABEL).messages.size)
            assertEquals(1, manager.getFolder(user, "Sparkasse").messages.size)
            val bodies = get("/api/status").bodyAsText() + get("/api/transactions").bodyAsText()
            assertTrue(secret !in bodies)
        }
    }

    @Test
    fun credentialsComeFromTheEnvironmentOnly() {
        val config = ImapConfig.fromEnv(
            mapOf("KONTOR_MAILBOX_USER" to " owner@gmail.com ", "KONTOR_MAILBOX_PASSWORD" to "abcd efgh ijkl mnop"),
        )!!
        assertEquals("owner@gmail.com", config.user)
        assertEquals("abcdefghijklmnop", config.password)
        assertEquals("imap.gmail.com", config.host)
        assertEquals(993, config.port)
        assertTrue("abcdefghijklmnop" !in config.toString())

        assertNull(ImapConfig.fromEnv(emptyMap()))
        assertNull(ImapConfig.fromEnv(mapOf("KONTOR_MAILBOX_USER" to "", "KONTOR_MAILBOX_PASSWORD" to "  ")))
        assertFailsWith<IllegalStateException> { ImapConfig.fromEnv(mapOf("KONTOR_MAILBOX_USER" to "a@b.c")) }
        assertFailsWith<IllegalStateException> { ImapConfig.fromEnv(mapOf("KONTOR_MAILBOX_PASSWORD" to "pw")) }
        val other = ImapConfig.fromEnv(
            mapOf("KONTOR_MAILBOX_USER" to "u", "KONTOR_MAILBOX_PASSWORD" to "p", "KONTOR_MAILBOX_HOST" to "imap.example.org", "KONTOR_MAILBOX_PORT" to "143"),
        )!!
        assertEquals("imap.example.org" to 143, other.host to other.port)
    }

}
