package kontor.server

import com.icegreen.greenmail.user.GreenMailUser
import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import jakarta.mail.Flags
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kontor.shared.SelectorType
import kotlinx.datetime.LocalDate
import java.io.ByteArrayInputStream
import java.net.ServerSocket
import java.util.Date
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The IMAP adapter against GreenMail, an in-process IMAP server. GreenMail speaks plain IMAP, not Gmail's
 * extensions (no X-GM-LABELS, no special-use folder attributes), so Gmail-only behaviour is not covered here.
 */
class ImapMailboxTest {
    private val login = "owner@example.net"
    private val password = "app-password-123"
    private val port = ServerSocket(0).use { it.localPort }
    private lateinit var greenMail: GreenMail
    private lateinit var user: GreenMailUser

    private fun startServer() {
        greenMail = GreenMail(ServerSetup(port, "127.0.0.1", ServerSetup.PROTOCOL_IMAP))
        greenMail.start()
        user = greenMail.setUser(login, login, password)
    }

    @BeforeTest
    fun setUp() = startServer()

    @AfterTest
    fun tearDown() {
        greenMail.stop()
    }

    private fun config(password: String = this.password) = ImapConfig(
        host = "127.0.0.1",
        port = port,
        user = login,
        password = password,
        ssl = false,
        allMailFolder = ALL_MAIL,
    )

    private fun mailbox() = ImapMailbox(config())

    private fun rawMail(
        messageId: String,
        from: String = "kontowecker@sparkasse.de",
        authenticationResults: String? = "mx.google.com; dkim=pass header.i=@sparkasse.de header.s=s1 header.b=abc; spf=pass smtp.mailfrom=sparkasse.de",
    ) = buildString {
        authenticationResults?.let { append("Authentication-Results: $it\r\n") }
        append("From: Sparkasse <$from>\r\nTo: $login\r\nSubject: Ihr Umsatzwecker\r\nMessage-ID: <$messageId>\r\n")
        append("Date: Fri, 13 Mar 2026 10:15:00 +0100\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nMarkt Beispiel: -23,47 EUR\r\n")
    }

    /** Puts [raw] into [folders] (created on demand), received at [receivedAt]. */
    private fun deliver(raw: String, receivedAt: String, vararg folders: String) {
        val manager = greenMail.managers.imapHostManager
        for (name in folders) {
            val folder = manager.getFolder(user, name) ?: manager.createMailbox(user, name)
            val message = MimeMessage(Session.getInstance(Properties()), ByteArrayInputStream(raw.toByteArray()))
            folder.appendMessage(message, Flags(), Date.from(java.time.Instant.parse(receivedAt)))
        }
    }

    private fun ids(messages: List<MailboxMessage>) = messages.map { it.messageId }.toSet()

    private fun count(folder: String) = greenMail.managers.imapHostManager.getFolder(user, folder).messages.size

    @Test
    fun selectsByLabelFolder() {
        deliver(rawMail("in-label@x"), "2026-03-13T09:15:00Z", "Sparkasse")
        deliver(rawMail("other-label@x"), "2026-03-13T09:16:00Z", "Anderes")

        val found = mailbox().list(SelectorType.LABEL, "Sparkasse", LocalDate(2026, 3, 1))

        assertEquals(setOf("<in-label@x>"), ids(found))
    }

    @Test
    fun anUnknownLabelSelectsNothing() {
        assertEquals(emptyList(), mailbox().list(SelectorType.LABEL, "Gibt es nicht", LocalDate(2026, 3, 1)))
    }

    @Test
    fun selectsBySenderAcrossAllMail() {
        deliver(rawMail("from-bank@x"), "2026-03-13T09:15:00Z", ALL_MAIL, "INBOX")
        deliver(rawMail("from-other@x", from = "newsletter@example.com"), "2026-03-13T09:16:00Z", ALL_MAIL)
        deliver(rawMail("lookalike@x", from = "xkontowecker@sparkasse.de"), "2026-03-13T09:17:00Z", ALL_MAIL)

        val found = mailbox().list(SelectorType.SENDER, "Kontowecker@Sparkasse.de", LocalDate(2026, 3, 1))

        assertEquals(setOf("<from-bank@x>"), ids(found))
    }

    @Test
    fun onlyReturnsMessagesReceivedOnOrAfterTheSinceDate() {
        deliver(rawMail("old@x"), "2026-03-09T22:59:00Z", "Sparkasse") // 23:59 on the 9th in Berlin
        deliver(rawMail("first-day@x"), "2026-03-09T23:00:00Z", "Sparkasse") // 00:00 on the 10th in Berlin
        deliver(rawMail("later@x"), "2026-03-20T12:00:00Z", "Sparkasse")

        val found = mailbox().list(SelectorType.LABEL, "Sparkasse", LocalDate(2026, 3, 10))

        assertEquals(setOf("<first-day@x>", "<later@x>"), ids(found))
        assertEquals(Instant.parse("2026-03-09T23:00:00Z"), found.single { it.messageId == "<first-day@x>" }.receivedAt)
    }

    @Test
    fun neverReadsSpam() {
        deliver(rawMail("spam@x"), "2026-03-13T09:15:00Z", "[Gmail]/Spam")
        deliver(rawMail("junk@x"), "2026-03-13T09:15:00Z", "Spam")
        val since = LocalDate(2026, 3, 1)

        val mailbox = mailbox()
        assertEquals(emptyList(), mailbox.list(SelectorType.LABEL, "[Gmail]/Spam", since))
        assertEquals(emptyList(), mailbox.list(SelectorType.LABEL, "[google mail]/spam", since))
        assertEquals(emptyList(), mailbox.list(SelectorType.LABEL, "Spam", since))
        assertEquals(emptyList(), mailbox.list(SelectorType.SENDER, "kontowecker@sparkasse.de", since))
    }

    @Test
    fun readingLeavesTheOwnersMailUnread() {
        deliver(rawMail("unread@x"), "2026-03-13T09:15:00Z", "Sparkasse")
        val mailbox = mailbox()

        val message = mailbox.list(SelectorType.LABEL, "Sparkasse", LocalDate(2026, 3, 1)).single()
        val raw = mailbox.fetchRaw(message)

        assertTrue(raw.contains("Markt Beispiel: -23,47 EUR"))
        assertTrue(raw.contains("Message-ID: <unread@x>"))
        val stored = greenMail.managers.imapHostManager.getFolder(user, "Sparkasse").messages
        assertEquals(0, stored.count { it.isSet(Flags.Flag.SEEN) })
    }

    @Test
    fun exposesDkimPassDomainsOfTheReceivingServer() {
        deliver(rawMail("dkim@x"), "2026-03-13T09:15:00Z", "Sparkasse")
        deliver(
            rawMail("two-sigs@x", authenticationResults = "mx.google.com; dkim=pass header.d=sparkasse.de; dkim=fail header.d=evil.example; dkim=pass header.i=@Mailer.Example"),
            "2026-03-13T09:16:00Z", "Sparkasse",
        )
        deliver(rawMail("fail@x", authenticationResults = "mx.google.com; dkim=fail header.i=@sparkasse.de"), "2026-03-13T09:17:00Z", "Sparkasse")
        deliver(rawMail("none@x", authenticationResults = null), "2026-03-13T09:18:00Z", "Sparkasse")
        deliver(rawMail("foreign@x", authenticationResults = "mx.evil.example; dkim=pass header.i=@sparkasse.de"), "2026-03-13T09:19:00Z", "Sparkasse")
        // A forged header further down must not count; only the top one of our own server does.
        deliver(
            "Authentication-Results: mx.google.com; dkim=fail header.i=@sparkasse.de\r\n" + rawMail("forged@x", authenticationResults = "mx.google.com; dkim=pass header.i=@sparkasse.de"),
            "2026-03-13T09:20:00Z", "Sparkasse",
        )

        val found = mailbox().list(SelectorType.LABEL, "Sparkasse", LocalDate(2026, 3, 1)).associateBy { it.messageId }

        assertEquals(setOf("sparkasse.de"), found.getValue("<dkim@x>").dkimPassDomains)
        assertTrue(found.getValue("<dkim@x>").dkimPass("SPARKASSE.de"))
        assertEquals(setOf("sparkasse.de", "mailer.example"), found.getValue("<two-sigs@x>").dkimPassDomains)
        assertEquals(emptySet(), found.getValue("<fail@x>").dkimPassDomains)
        assertEquals(emptySet(), found.getValue("<none@x>").dkimPassDomains)
        assertEquals(emptySet(), found.getValue("<foreign@x>").dkimPassDomains)
        assertEquals(emptySet(), found.getValue("<forged@x>").dkimPassDomains)
    }

    @Test
    fun addingTheImportedLabelKeepsEveryExistingLabel() {
        deliver(rawMail("labelled@x"), "2026-03-13T09:15:00Z", "Sparkasse", "Wichtig", ALL_MAIL, "INBOX")
        val mailbox = mailbox()

        val message = mailbox.list(SelectorType.LABEL, "Sparkasse", LocalDate(2026, 3, 1)).single()
        mailbox.addLabel(message, IMPORTED_LABEL)
        mailbox.addLabel(message, "Zusatz")
        mailbox.addLabel(message, IMPORTED_LABEL) // idempotent

        listOf("Sparkasse", "Wichtig", ALL_MAIL, "INBOX", IMPORTED_LABEL, "Zusatz").forEach { assertEquals(1, count(it), it) }
        // The original is untouched and still selectable by its old label; the new label finds the message too.
        assertEquals(setOf("<labelled@x>"), ids(mailbox.list(SelectorType.LABEL, "Sparkasse", LocalDate(2026, 3, 1))))
        assertEquals(setOf("<labelled@x>"), ids(mailbox.list(SelectorType.LABEL, IMPORTED_LABEL, LocalDate(2026, 3, 1))))
    }

    @Test
    fun aMessageFoundBySenderCanBeLabelledToo() {
        deliver(rawMail("by-sender@x"), "2026-03-13T09:15:00Z", ALL_MAIL)
        val mailbox = mailbox()

        val message = mailbox.list(SelectorType.SENDER, "kontowecker@sparkasse.de", LocalDate(2026, 3, 1)).single()
        mailbox.addLabel(message, IMPORTED_LABEL)

        assertEquals(1, count(IMPORTED_LABEL))
        assertEquals(1, count(ALL_MAIL))
    }

    @Test
    fun checkConnectionPassesWithGoodCredentialsAndFailsWithoutLeakingThem() {
        mailbox().checkConnection()

        val failure = assertFailsWith<Exception> { ImapMailbox(config(password = "wrong-secret-9")).checkConnection() }
        val text = generateSequence<Throwable>(failure) { it.cause }.joinToString(" | ") { it.message.orEmpty() }
        assertTrue("wrong-secret-9" !in text, text)
    }

    @Test
    fun unreachableServerFailsCleanly() {
        val dead = ImapMailbox(config().copy(port = ServerSocket(0).use { it.localPort }))
        assertFailsWith<Exception> { dead.checkConnection() }
        assertFailsWith<Exception> { dead.list(SelectorType.LABEL, "Sparkasse", LocalDate(2026, 3, 1)) }
    }

    @Test
    fun reconnectsAfterTheServerDroppedTheConnection() {
        deliver(rawMail("again@x"), "2026-03-13T09:15:00Z", "Sparkasse")
        val mailbox = mailbox()
        assertEquals(1, mailbox.list(SelectorType.LABEL, "Sparkasse", LocalDate(2026, 3, 1)).size)

        greenMail.stop()
        startServer()
        deliver(rawMail("again@x"), "2026-03-13T09:15:00Z", "Sparkasse")

        assertEquals(1, mailbox.list(SelectorType.LABEL, "Sparkasse", LocalDate(2026, 3, 1)).size)
    }

    @Test
    fun theConfigNeverPrintsThePassword() {
        assertTrue(password !in config().toString())
    }

    private companion object {
        const val ALL_MAIL = "[Gmail]/All Mail"
    }
}
