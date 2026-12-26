package kontor.core

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import jakarta.mail.Flags
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import java.io.ByteArrayInputStream
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Date
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class MailboxConnectionTest {
    @Test
    fun statusReportsAWorkingConnection() = kontorTest {
        val status = service.status()
        assertEquals(true, status.mailboxConnection?.ok)
        assertNull(status.mailboxConnection?.error)
    }

    @Test
    fun statusReportsAConnectionErrorWithAMessageAndRecovers() = kontorTest {
        mailbox.failure = IllegalStateException("Authentication failed")
        clock.now = clock.now + 40.seconds

        val broken = service.status().mailboxConnection
        assertEquals(false, broken?.ok)
        assertEquals("Postfach nicht erreichbar: Authentication failed", broken?.error)

        mailbox.failure = null
        clock.now = clock.now + 40.seconds
        assertEquals(true, service.status().mailboxConnection?.ok)
    }

    @Test
    fun theConnectionIsNotCheckedOnEveryStatusRequest() = kontorTest {
        assertEquals(true, service.status().mailboxConnection?.ok)
        mailbox.failure = IllegalStateException("down")

        assertEquals(true, service.status().mailboxConnection?.ok)
        clock.now = clock.now + 31.seconds
        assertEquals(false, service.status().mailboxConnection?.ok)
    }

    @Test
    fun reconfiguringTheMailboxClearsCachedConnectionAndSwitchesDomain() = kontorTest(withMailbox = false) {
        assertNull(service.status().mailboxConnection)
        assertEquals(false, service.status().mailbox.configured)

        val fake = FakeMailbox()
        service.reconfigureMailbox(fake, "example-bank.de")
        assertEquals(true, service.status().mailbox.configured)
        assertEquals(true, service.status().mailboxConnection?.ok)

        service.reconfigureMailbox(null)
        assertEquals(false, service.status().mailbox.configured)
        assertNull(service.status().mailboxConnection)
    }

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

    private fun withRealMailbox(config: ImapConfig, block: suspend (KontorService) -> Unit) {
        val dbFile = Files.createTempFile("kontor-test", ".db")
        try {
            JdbcSqlDatabase(dbFile).use { db ->
                initializeSchema(db)
                runBlocking { block(KontorService(db, mailbox = ImapMailbox(config))) }
            }
        } finally {
            Files.deleteIfExists(dbFile)
        }
    }

    @Test
    fun aWrongPasswordShowsAsAConnectionErrorWithoutLeakingCredentials() = withGreenMail { port, _ ->
        val wrong = "wrong-pw-0000"
        withRealMailbox(imapConfig(port, wrong)) { service ->
            val status = service.status()
            service.pull()

            assertEquals(false, status.mailboxConnection?.ok)
            val err = status.mailboxConnection?.error.orEmpty()
            assertTrue(err.startsWith("Postfach nicht erreichbar"), err)
            assertTrue(wrong !in err, err)
            assertTrue(secret !in err, err)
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

        withRealMailbox(imapConfig(port, secret)) { service ->
            val giro = service.accounts().single { it.name == "Giro" }
            service.createImportRule(ImportRuleRequest(SelectorType.LABEL, "Sparkasse", giro.id, LocalDate(2026, 3, 1)))

            assertEquals(true, service.status().mailboxConnection?.ok)
            val result = service.pull()

            assertEquals(PullResult(newEmails = 1, transactions = 1), result)
            assertEquals(1, manager.getFolder(user, IMPORTED_LABEL).messages.size)
            assertEquals(1, manager.getFolder(user, "Sparkasse").messages.size)
        }
    }
}
