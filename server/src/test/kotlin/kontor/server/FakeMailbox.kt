package kontor.server

import kontor.shared.SelectorType
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Instant

/**
 * In-memory [Mailbox] loaded from `.eml` fixtures under `src/test/resources/emails/`.
 * Received date, labels, sender and DKIM results are set by the test; the Message-ID comes from the fixture
 * unless overridden.
 */
class FakeMailbox : Mailbox {
    class Entry(
        val message: MailboxMessage,
        val raw: String,
        val from: String,
        val labels: MutableSet<String>,
    )

    private val entries = CopyOnWriteArrayList<Entry>()
    private val handles = ConcurrentHashMap<String, Entry>()

    /** While set, [list] fails with it: the Mailbox is unreachable. */
    @Volatile
    var failure: Exception? = null

    /** Artificial latency of [list], to make concurrent Pulls overlap. */
    @Volatile
    var listDelayMillis = 0L

    /** Adds the fixture `emails/<fixture>.eml` and returns its Message-ID. */
    fun add(
        fixture: String,
        receivedAt: Instant,
        labels: Set<String> = emptySet(),
        from: String = "kontowecker@sparkasse.de",
        dkimPass: Set<String> = setOf(DEFAULT_BANK_DOMAIN),
        messageId: String? = null,
    ): String {
        val raw = FakeMailbox::class.java.getResourceAsStream("/emails/$fixture.eml")!!.readBytes().toString(Charsets.UTF_8)
        val id = messageId ?: Regex("(?im)^Message-ID:\\s*(<[^>]+>)").find(raw)!!.groupValues[1]
        val entry = Entry(
            MailboxMessage("h${entries.size}", id, receivedAt, dkimPass),
            raw,
            from,
            labels.toMutableSet(),
        )
        entries += entry
        handles[entry.message.handle] = entry
        return id
    }

    fun labelsOf(messageId: String): Set<String> = entries.single { it.message.messageId == messageId }.labels.toSet()

    override fun list(type: SelectorType, selector: String, since: LocalDate): List<MailboxMessage> {
        if (listDelayMillis > 0) Thread.sleep(listDelayMillis)
        failure?.let { throw it }
        return entries.filter { e ->
            e.message.receivedAt.toLocalDateTime(TimeZone.of("Europe/Berlin")).date >= since &&
                when (type) {
                    SelectorType.LABEL -> selector in e.labels
                    SelectorType.SENDER -> e.from.equals(selector, ignoreCase = true)
                }
        }.map { it.message }
    }

    override fun checkConnection() {
        failure?.let { throw it }
    }

    override fun fetchRaw(message: MailboxMessage): String = handles.getValue(message.handle).raw

    override fun addLabel(message: MailboxMessage, label: String) {
        handles.getValue(message.handle).labels += label
    }
}
