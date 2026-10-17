package kontor.server

import jakarta.mail.Address
import jakarta.mail.FetchProfile
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.Store
import jakarta.mail.internet.InternetAddress
import jakarta.mail.search.AndTerm
import jakarta.mail.search.ComparisonTerm
import jakarta.mail.search.FromStringTerm
import jakarta.mail.search.HeaderTerm
import jakarta.mail.search.ReceivedDateTerm
import jakarta.mail.search.SearchTerm
import kontor.shared.SelectorType
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import org.eclipse.angus.mail.imap.IMAPFolder
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.Properties
import kotlin.time.Instant

/**
 * Connection settings of the IMAP [Mailbox]. The password must never leave the process: [toString] hides it and
 * nothing here is part of any API model.
 */
data class ImapConfig(
    val host: String = "imap.gmail.com",
    val port: Int = 993,
    val user: String,
    val password: String,
    val ssl: Boolean = true,
    /** Where sender-based Import Rules search when the server does not mark an All Mail folder (`\All`). */
    val allMailFolder: String = "[Gmail]/All Mail",
    /** Only an Authentication-Results header written by this server is believed (Gmail: `mx.google.com`). */
    val authservId: String = "mx.google.com",
) {
    override fun toString() = "ImapConfig(host=$host, port=$port, user=$user, ssl=$ssl, password=***)"

    companion object {
        /**
         * Reads `KONTOR_MAILBOX_USER` and `KONTOR_MAILBOX_PASSWORD` (a Gmail app password; spaces are ignored) and,
         * for other providers, `KONTOR_MAILBOX_HOST` / `KONTOR_MAILBOX_PORT`. Null when neither credential is set
         * (no Mailbox configured); setting only one of them is a configuration error.
         */
        fun fromEnv(env: Map<String, String> = System.getenv()): ImapConfig? {
            fun get(name: String) = env[name]?.trim()?.takeIf { it.isNotEmpty() }
            val user = get("KONTOR_MAILBOX_USER")
            val password = get("KONTOR_MAILBOX_PASSWORD")?.filterNot { it.isWhitespace() }
            if (user == null && password == null) return null
            check(user != null && password != null) { "KONTOR_MAILBOX_USER and KONTOR_MAILBOX_PASSWORD must be set together" }
            val defaults = ImapConfig(user = user, password = password)
            return defaults.copy(
                host = get("KONTOR_MAILBOX_HOST") ?: defaults.host,
                port = get("KONTOR_MAILBOX_PORT")?.toInt() ?: defaults.port,
            )
        }
    }
}

/** The Mailbox could not be used; the message is safe to show to the owner (it never contains credentials). */
class MailboxException(message: String) : Exception(message)

/**
 * The [Mailbox] over IMAP (ADR-0002), written for Gmail but plain IMAP otherwise.
 *
 * - A label is an IMAP folder; sender-based rules search the All Mail folder (found by its `\All` attribute, else
 *   [ImapConfig.allMailFolder]). The Spam folder (`\Junk` attribute, or named like Spam) is never opened.
 * - Messages are read with BODY.PEEK, so the owner's mail stays unread.
 * - [addLabel] COPYs the message into the label's folder (created on demand). On Gmail that is how a label is
 *   added: the message gains the label and keeps all others. On plain IMAP (GreenMail) the copy is a second
 *   message in the new folder and the original is untouched. Nothing is ever deleted or flagged.
 * - Handles are `uidValidity:uid:folder`; a handle from before a UIDVALIDITY change is refused.
 *
 * One connection is kept and reopened when the server dropped it. Calls are serialised.
 */
class ImapMailbox(private val config: ImapConfig) : Mailbox {
    private val log = LoggerFactory.getLogger(ImapMailbox::class.java)
    private val lock = Any()
    private val session: Session = Session.getInstance(sessionProperties())
    private val protocol = if (config.ssl) "imaps" else "imap"
    private var store: Store? = null
    private var special: SpecialFolders = SpecialFolders()

    private class SpecialFolders(val allMail: String? = null, val junk: Set<String> = emptySet())

    override fun checkConnection() {
        withStore { }
    }

    override fun list(type: SelectorType, selector: String, since: LocalDate): List<MailboxMessage> = withStore { store ->
        val name = when (type) {
            SelectorType.LABEL -> selector
            SelectorType.SENDER -> special.allMail ?: config.allMailFolder
        }
        if (isSpam(name)) {
            log.warn("Not reading '{}': it is the Spam folder", name)
            return@withStore emptyList()
        }
        withFolder(store, name, Folder.READ_ONLY) { folder ->
            if (folder == null) {
                log.info("Mailbox has no folder '{}' (Import Rule {} {})", name, type, selector)
                return@withFolder emptyList()
            }
            // IMAP SINCE has day granularity in the server's time zone; ask one day early, then filter exactly.
            val searchFrom = Date.from(java.time.Instant.ofEpochMilli(since.minus(DatePeriod(days = 1)).atStartOfDayIn(KONTOR_ZONE).toEpochMilliseconds()))
            val dateTerm: SearchTerm = ReceivedDateTerm(ComparisonTerm.GE, searchFrom)
            val term = if (type == SelectorType.SENDER) AndTerm(dateTerm, FromStringTerm(selector)) else dateTerm
            val found = folder.search(term)
            val profile = FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE)
                add(IMAPFolder.FetchProfileItem.HEADERS)
            }
            folder.fetch(found, profile)
            val uidValidity = folder.uidValidity
            found.mapNotNull { message -> toMailboxMessage(folder, uidValidity, message, type, selector, since) }
        }
    }

    override fun fetchRaw(message: MailboxMessage): String = withStore { store ->
        withMessage(store, message) { _, found ->
            val out = ByteArrayOutputStream()
            found.writeTo(out)
            out.toString(Charsets.UTF_8)
        }
    }

    override fun addLabel(message: MailboxMessage, label: String) = withStore { store ->
        val (_, _, source) = parseHandle(message.handle)
        if (source == label) return@withStore
        if (isSpam(label)) throw MailboxException("Refusing to label into the Spam folder")
        withMessage(store, message) { folder, found ->
            val target = store.getFolder(label)
            if (!target.exists()) target.create(Folder.HOLDS_MESSAGES)
            target.open(Folder.READ_ONLY)
            val present = try {
                target.search(HeaderTerm("Message-ID", message.messageId)).any { it.getHeader("Message-ID")?.firstOrNull() == message.messageId }
            } finally {
                target.close(false)
            }
            if (!present) folder.copyMessages(arrayOf(found), target)
        }
    }

    private fun toMailboxMessage(
        folder: IMAPFolder,
        uidValidity: Long,
        message: Message,
        type: SelectorType,
        selector: String,
        since: LocalDate,
    ): MailboxMessage? {
        val messageId = message.getHeader("Message-ID")?.firstOrNull()?.trim()
        if (messageId.isNullOrEmpty()) {
            log.warn("Ignoring a message without Message-ID in '{}'", folder.fullName)
            return null
        }
        if (type == SelectorType.SENDER && !message.from.orEmpty().any { sameAddress(it, selector) }) return null
        val receivedAt = Instant.fromEpochMilliseconds((message.receivedDate ?: return null).time)
        if (receivedAt.toLocalDateTime(KONTOR_ZONE).date < since) return null
        return MailboxMessage(
            handle = "$uidValidity:${folder.getUID(message)}:${folder.fullName}",
            messageId = messageId,
            receivedAt = receivedAt,
            dkimPassDomains = dkimPassDomains(message.getHeader("Authentication-Results")?.toList().orEmpty(), config.authservId),
        )
    }

    private fun sameAddress(address: Address, wanted: String) =
        address is InternetAddress && address.address.equals(wanted.trim(), ignoreCase = true)

    private fun <T> withMessage(store: Store, message: MailboxMessage, block: (IMAPFolder, Message) -> T): T {
        val (uidValidity, uid, name) = parseHandle(message.handle)
        return withFolder(store, name, Folder.READ_ONLY) { folder ->
            if (folder == null || folder.uidValidity != uidValidity) throw MailboxException("Postfach hat sich verändert, bitte erneut abrufen")
            val found = folder.getMessageByUID(uid) ?: throw MailboxException("Nachricht nicht mehr im Postfach")
            block(folder, found)
        }
    }

    private fun <T> withFolder(store: Store, name: String, mode: Int, block: (IMAPFolder?) -> T): T {
        val folder = store.getFolder(name) as IMAPFolder
        if (!folder.exists() || folder.type and Folder.HOLDS_MESSAGES == 0) return block(null)
        folder.open(mode)
        try {
            return block(folder)
        } finally {
            runCatching { folder.close(false) }
        }
    }

    private fun parseHandle(handle: String): Triple<Long, Long, String> {
        val parts = handle.split(':', limit = 3)
        require(parts.size == 3) { "Not an IMAP handle: $handle" }
        return Triple(parts[0].toLong(), parts[1].toLong(), parts[2])
    }

    private fun isSpam(folder: String): Boolean {
        val normalized = folder.trim().lowercase()
        return normalized == "spam" || normalized.endsWith("/spam") || normalized.endsWith("/junk") ||
            normalized == "junk" || folder in special.junk
    }

    private fun <T> withStore(block: (Store) -> T): T = synchronized(lock) {
        val connected = connectedStore()
        try {
            block(connected)
        } catch (e: Exception) {
            // The connection may be the problem; start fresh next time.
            runCatching { connected.close() }
            store = null
            throw e
        }
    }

    private fun connectedStore(): Store {
        store?.let { if (runCatching { it.isConnected }.getOrDefault(false)) return it }
        runCatching { store?.close() }
        store = null
        val fresh = session.getStore(protocol)
        try {
            fresh.connect(config.host, config.port, config.user, config.password)
        } catch (e: Exception) {
            // Whatever the server or JavaMail say, never let the password travel with it.
            val message = generateSequence<Throwable>(e) { it.cause }.mapNotNull { it.message }.firstOrNull().orEmpty()
            throw MailboxException(redact(message).ifBlank { "Verbindung fehlgeschlagen" })
        }
        special = discoverSpecialFolders(fresh)
        store = fresh
        return fresh
    }

    private fun discoverSpecialFolders(store: Store): SpecialFolders = try {
        val all = store.defaultFolder.list("*").filterIsInstance<IMAPFolder>()
        fun with(attribute: String) = all.filter { f -> f.attributes.any { it.equals(attribute, ignoreCase = true) } }.map { it.fullName }
        SpecialFolders(allMail = with("\\All").firstOrNull(), junk = with("\\Junk").toSet())
    } catch (e: Exception) {
        log.warn("Could not list the Mailbox folders; using configured names only", e)
        SpecialFolders()
    }

    private fun redact(text: String) = listOf(config.password, config.user).filter { it.isNotEmpty() }.fold(text) { acc, secret -> acc.replace(secret, "***") }

    private fun sessionProperties() = Properties().apply {
        val prefix = if (config.ssl) "mail.imaps" else "mail.imap"
        setProperty("$prefix.peek", "true")
        setProperty("$prefix.connectiontimeout", "20000")
        setProperty("$prefix.timeout", "60000")
        setProperty("$prefix.writetimeout", "60000")
        if (config.ssl) setProperty("$prefix.ssl.checkserveridentity", "true")
    }
}

/**
 * The domains with `dkim=pass` in the Authentication-Results header our own server ([authservId]) wrote. [headers]
 * are in message order; the first one of that server counts and the rest, which the sender could have forged,
 * are ignored. The domain is the `header.d` of the signature, or the domain of its `header.i` identity.
 */
internal fun dkimPassDomains(headers: List<String>, authservId: String): Set<String> {
    val header = headers.map { it.replace(Regex("\\s+"), " ").trim() }.firstOrNull { h ->
        h.substringBefore(';').trim().substringBefore(' ').equals(authservId, ignoreCase = true)
    } ?: return emptySet()
    return header.split(';').drop(1).mapNotNull { result ->
        if (!Regex("^\\s*dkim\\s*=\\s*pass\\b", RegexOption.IGNORE_CASE).containsMatchIn(result)) return@mapNotNull null
        val d = Regex("header\\.d\\s*=\\s*\"?([^\\s;\"]+)", RegexOption.IGNORE_CASE).find(result)?.groupValues?.get(1)
        val i = Regex("header\\.i\\s*=\\s*\"?([^\\s;\"]+)", RegexOption.IGNORE_CASE).find(result)?.groupValues?.get(1)?.substringAfterLast('@')
        (d ?: i)?.lowercase()?.takeIf { it.isNotEmpty() }
    }.toSet()
}
