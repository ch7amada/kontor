package kontor.core

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.plus
import kotlin.time.Instant

/** Error code when trying to change bank facts of an imported Transaction. */
const val IMPORTED_FIELD_LOCKED = "imported_field_locked"

enum class KontorErrorKind {
    BAD_REQUEST,
    NOT_FOUND,
    CONFLICT,
    LOCKED,
    UNCONFIGURED,
}

/** Domain or validation failure with a German user-facing [message]. */
class KontorException(
    override val message: String,
    val kind: KontorErrorKind = KontorErrorKind.BAD_REQUEST,
    val code: String? = null,
) : Exception(message)

/** Money is always a [Long] count of euro cents; there is no floating-point amount anywhere. */

enum class Direction { OUT, IN }

enum class Origin { EMAIL, MANUAL }

/** What an Account is, independent of its name: the Giro account Transaction Emails report on, or Bargeld (cash). */
enum class AccountKind { GIRO, CASH }

data class Account(val id: Long, val name: String, val kind: AccountKind? = null)

/** Create a manual Transaction. [amountCents] is the positive magnitude; [direction] decides the sign. */
data class CreateTransactionRequest(
    val accountId: Long,
    val date: LocalDate,
    val amountCents: Long,
    val direction: Direction,
    val merchant: String,
    val note: String? = null,
    /** The amount and currency it was charged in, when that was not EUR; kept for reference only. */
    val originalAmount: OriginalAmount? = null,
)

/** [amountCents] is signed: negative for outgoing, positive for incoming. */
data class Transaction(
    val id: Long,
    val accountId: Long,
    val date: LocalDate,
    val amountCents: Long,
    val direction: Direction,
    val merchant: String,
    val note: String? = null,
    val origin: Origin,
    val createdAt: Instant,
    /** Null while uncategorized. */
    val categoryId: Long? = null,
    /** The Transaction Email this Transaction came from or was entered for (Review); null for plain manual Transactions. */
    val emailId: Long? = null,
    /** The Original Amount, if the owner entered one; never part of any total. */
    val originalAmount: OriginalAmount? = null,
    /** True when its Category is a Category Exception: independent of the Merchant Category, in both directions. */
    val categoryException: Boolean = false,
)

/** A Category (Kategorie). The list is flat; the id stays stable when it is renamed. */
data class Category(val id: Long, val name: String)

/**
 * Edit a Transaction. **A null (omitted) field means "unchanged"**, for every field.
 * Clearing is explicit: a blank [note] removes the note, [clearCategory] makes the Transaction uncategorized
 * (sending both [categoryId] and [clearCategory] is rejected), [clearOriginalAmount] removes the Original Amount
 * (likewise rejected together with [originalAmount]).
 *
 * [categoryException] decides whether the Category stays with this Transaction alone (true) or is also taught as the
 * Merchant Category (false). Turning it off teaches the Transaction's Category even when [categoryId] is unchanged.
 *
 * [categoryId], [categoryException] and [note] can be edited on every Transaction. The other fields (bank facts, and the Original Amount)
 * can be edited on manual Transactions only; on an imported one (origin [Origin.EMAIL]) changing one of them throws
 * [KontorException] with [IMPORTED_FIELD_LOCKED] (the unchanged value may be resent).
 * As in [CreateTransactionRequest], [amountCents] is the positive magnitude and [direction] decides the sign.
 */
data class UpdateTransactionRequest(
    val categoryId: Long? = null,
    val clearCategory: Boolean = false,
    val note: String? = null,
    val accountId: Long? = null,
    val date: LocalDate? = null,
    val amountCents: Long? = null,
    val direction: Direction? = null,
    val merchant: String? = null,
    val originalAmount: OriginalAmount? = null,
    val clearOriginalAmount: Boolean = false,
    val categoryException: Boolean? = null,
)

/** A Merchant Category: existing uncategorized and new Transactions of [merchant] (exact string) get [categoryId]. */
data class MerchantCategory(val merchant: String, val categoryId: Long)

/** What an Importregel selects Transaction Emails by. */
enum class SelectorType { LABEL, SENDER }

/** An Import Rule: which emails to import, the Account their Transactions belong to, and the Backfill start date. */
data class ImportRule(
    val id: Long,
    val selectorType: SelectorType,
    val selector: String,
    val accountId: Long,
    val startDate: LocalDate,
)

/** Create or replace an Import Rule. */
data class ImportRuleRequest(
    val selectorType: SelectorType,
    val selector: String,
    val accountId: Long,
    val startDate: LocalDate,
)

/** What one Pull did. Counts are for this Pull only. */
data class PullResult(
    /** Transaction Emails recorded for the first time. */
    val newEmails: Int = 0,
    /** Transactions created from them. */
    val transactions: Int = 0,
    /** New emails that could not be read and went to Review (they created no Transactions). */
    val unreadable: Int = 0,
    /** Emails ignored because the bank's DKIM check did not pass. */
    val skippedDkim: Int = 0,
)

/** Mailbox status shown in Einstellungen and used for the Prüfen badge. */
data class MailboxStatus(
    /** False while no Mailbox connection is configured. */
    val configured: Boolean = false,
    /** When the last Pull finished (successfully or not). */
    val lastPullAt: Instant? = null,
    /** Set when the last Pull failed on any Import Rule; cleared by the next fully successful Pull. */
    val lastError: String? = null,
    /** Emails in Review (ProcessedEmail state in-review). */
    val reviewCount: Int = 0,
    /** Emails the last Pull skipped because they carried no DKIM pass for the bank's domain. */
    val lastSkippedDkim: Int = 0,
    /** The domains those skipped emails did pass DKIM for, sorted: shows a wrong bank domain at a glance. */
    val lastSkippedDomains: List<String> = emptyList(),
)

/** Whether the Postfach can be reached right now with the configured credentials. */
data class MailboxConnection(
    val ok: Boolean,
    /** Why not, in German; never contains credentials. */
    val error: String? = null,
)

/** Health and Mailbox state of Kontor. */
data class KontorStatus(
    val mailbox: MailboxStatus = MailboxStatus(),
    /** A live check of the Mailbox connection; null while no Mailbox is configured. */
    val mailboxConnection: MailboxConnection? = null,
)

/** A Transaction Email waiting in Review. */
data class ReviewEmail(
    val id: Long,
    /** When the email arrived in the Mailbox. */
    val receivedAt: Instant,
    /** The Account of the Import Rule that matched it; the default Account when resolving. */
    val accountId: Long,
    val subject: String? = null,
    /** The original email text: the plain-text body, or the whole raw message when no body can be decoded. */
    val text: String,
)

/** One hand-entered Transaction of a resolved email. [amountCents] is the positive magnitude; [direction] decides the sign. */
data class ResolveTransactionRequest(
    val date: LocalDate,
    val amountCents: Long,
    val direction: Direction,
    val merchant: String,
    val note: String? = null,
    val originalAmount: OriginalAmount? = null,
)

/** Resolve an email in Review into one or more Transactions on [accountId]. */
data class ResolveEmailRequest(
    val accountId: Long,
    val transactions: List<ResolveTransactionRequest>,
)

enum class GapState { OPEN, FILLED, ACKNOWLEDGED }

/**
 * A Gap (Lücke): the Balance one Transaction Email reported differs from the previous Balance plus its Transactions.
 * [missingCents] is signed like a Transaction amount (negative: money left the Account unseen) and is what a
 * manual Transaction has to amount to for the Gap to be filled. The range runs from the previous Balance's date
 * ([fromDate]) to the email's date ([toDate]).
 */
data class Gap(
    val id: Long,
    val accountId: Long,
    val fromDate: LocalDate,
    val toDate: LocalDate,
    val missingCents: Long,
    val state: GapState,
    val createdAt: Instant,
    /** When it was filled or acknowledged; null while open. */
    val resolvedAt: Instant? = null,
)

/**
 * The Balance of one Account as its latest Transaction Email reported it, plus the Transactions entered in Prüfen for
 * emails received after it; null if no email has reported one yet.
 */
data class AccountBalance(
    val accountId: Long,
    val name: String,
    val balanceCents: Long? = null,
    /** The date of the email that reported it, or of the latest email resolved in Prüfen after it. */
    val asOf: LocalDate? = null,
    val kind: AccountKind? = null,
)

/** The name of the bucket that collects Transactions without a Category. */
const val UNCATEGORIZED_LABEL = "Ohne Kategorie"

/**
 * One bar of the Kategorie chart. [netCents] is the Category's signed net total for the month (sum of all its
 * Transactions, incoming minus outgoing): positive for net income, negative for net spending, never 0 (a Category that
 * nets to zero is left out). [categoryId] is null for the bucket of Transactions without a Category.
 */
data class CategorySpending(
    val categoryId: Long? = null,
    val name: String,
    val netCents: Long,
)

/**
 * The time span shown in Übersicht's balance card: either one calendar month or a fixed inclusive custom date range.
 */
sealed interface SpendingPeriod {
    val from: LocalDate
    val to: LocalDate

    data class Month(val month: YearMonth) : SpendingPeriod {
        override val from: LocalDate = LocalDate(month.year, month.month, 1)
        override val to: LocalDate = from.plus(1, DateTimeUnit.MONTH).plus(-1, DateTimeUnit.DAY)
    }

    data class CustomRange(override val from: LocalDate, override val to: LocalDate) : SpendingPeriod {
        init {
            require(from <= to) { "Start date must not be after end date: $from > $to" }
        }
    }
}

/**
 * The overview for [period]: signed net total, net Einnahmen and net Ausgaben across categories, and one entry per
 * non-zero Category. [incomeCents] is the sum of positive-net [categories], [expenseCents] is the positive magnitude
 * of negative-net [categories], and [netCents] equals `incomeCents - expenseCents` (and
 * `categories.sumOf { it.netCents }`). [categories] is sorted from largest magnitude to smallest (ties: income before
 * spending, then name).
 */
data class Spending(
    val period: SpendingPeriod,
    val currentMonth: YearMonth,
    val netCents: Long = 0,
    val incomeCents: Long = 0,
    val expenseCents: Long = 0,
    val categories: List<CategorySpending> = emptyList(),
) {
    /** The selected calendar month when [period] is a [SpendingPeriod.Month]; null for a custom range. */
    val month: YearMonth? get() = (period as? SpendingPeriod.Month)?.month
}

/** The Übersicht data. [spending] is for the requested month, or the saved custom range, or the current month. */
data class Overview(
    val balances: List<AccountBalance> = emptyList(),
    val openGaps: List<Gap> = emptyList(),
    val spending: Spending? = null,
)
