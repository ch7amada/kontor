package kontor.shared

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** Money is always a [Long] count of euro cents; there is no floating-point amount anywhere in the API. */

@Serializable
enum class Direction { OUT, IN }

@Serializable
enum class Origin { EMAIL, MANUAL }

/** What an Account is, independent of its name: the Giro account the Transaction Emails report on, or Bargeld (cash). */
@Serializable
enum class AccountKind { GIRO, CASH }

/** [kind] is always set by the server; it is nullable only so an offline copy cached before it existed still reads. */
@Serializable
data class AccountDto(val id: Long, val name: String, val kind: AccountKind? = null)

/** Create a manual Transaction. [amountCents] is the positive magnitude; [direction] decides the sign. */
@Serializable
data class CreateTransactionRequest(
    val accountId: Long,
    val date: LocalDate,
    val amountCents: Long,
    val direction: Direction,
    val merchant: String,
    val note: String? = null,
    /** The amount and currency it was charged in, when that was not EUR; kept for reference only. */
    val originalAmount: OriginalAmountDto? = null,
)

/** [amountCents] is signed: negative for outgoing, positive for incoming. */
@Serializable
data class TransactionDto(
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
    /** True while [categoryId] is an unconfirmed Category Suggestion ("Vorschlag"); cleared when the owner confirms or changes it. */
    val suggested: Boolean = false,
    /** The Original Amount, if the owner entered one; never part of any total. */
    val originalAmount: OriginalAmountDto? = null,
)

@Serializable
data class ApiError(
    val message: String,
    /** A stable machine-readable reason (e.g. `imported_field_locked`) where clients need to react to it; otherwise null. */
    val code: String? = null,
)

/** Nightly database backup state. Both fields are null until the first attempt of that kind. */
@Serializable
data class BackupStatusDto(
    val lastSuccessAt: Instant? = null,
    val lastErrorAt: Instant? = null,
    val lastError: String? = null,
)

/** `GET /api/status`: server health. Backup and Mailbox sections. */
@Serializable
data class StatusDto(
    val backup: BackupStatusDto,
    val mailbox: MailboxStatusDto = MailboxStatusDto(),
    /** A live check of the Mailbox connection; null while no Mailbox is configured. */
    val mailboxConnection: MailboxConnectionDto? = null,
    /** Merchants still waiting for a Category Suggestion (queued, in flight or waiting for a retry). 0 while no Suggester is configured. */
    val suggestionsPending: Int = 0,
    /** Transactions carrying an unconfirmed Vorschlag (what `GET /api/suggestions` lists). */
    val suggestionsUnconfirmed: Int = 0,
    /** Why the last suggestion attempt failed, in German; null while the Suggester works. Cleared by the next success. */
    val suggestionsError: String? = null,
    /** When the earliest failed suggestion is tried again; null when none is waiting for a retry. */
    val suggestionsRetryAt: Instant? = null,
)

/** A Category (Kategorie). The list is flat; the id stays stable when it is renamed. */
@Serializable
data class CategoryDto(val id: Long, val name: String)

/** Create or rename a Category (`POST /api/categories`, `PUT /api/categories/{id}`). */
@Serializable
data class CategoryRequest(val name: String)

/**
 * Edit a Transaction (`PUT /api/transactions/{id}`). **A null (omitted) field means "unchanged"**, for every field.
 * Clearing is explicit: a blank [note] removes the note, [clearCategory] makes the Transaction uncategorized
 * (sending both [categoryId] and [clearCategory] is a 400), [clearOriginalAmount] removes the Original Amount (likewise
 * a 400 together with [originalAmount]).
 *
 * [categoryId] and [note] can be edited on every Transaction. The other fields (bank facts, and the Original Amount) can be edited on manual
 * Transactions only; on an imported one (origin [Origin.EMAIL]) the server answers 422 with code
 * `imported_field_locked` when one of them differs from the stored value (the unchanged value may be resent).
 * As in [CreateTransactionRequest], [amountCents] is the positive magnitude and [direction] decides the sign.
 */
@Serializable
data class UpdateTransactionRequest(
    val categoryId: Long? = null,
    val clearCategory: Boolean = false,
    val note: String? = null,
    val accountId: Long? = null,
    val date: LocalDate? = null,
    val amountCents: Long? = null,
    val direction: Direction? = null,
    val merchant: String? = null,
    val originalAmount: OriginalAmountDto? = null,
    val clearOriginalAmount: Boolean = false,
)

/** Confirm or change a Vorschlag (`POST /api/suggestions/{transactionId}/confirm`): [categoryId] becomes the Transaction's Category and the Merchant Category. */
@Serializable
data class ConfirmSuggestionRequest(val categoryId: Long)

/** A Merchant Category (`GET /api/merchant-categories`): new Transactions of [merchant] (exact string) start in [categoryId]. */
@Serializable
data class MerchantCategoryDto(val merchant: String, val categoryId: Long)

/** Change the Category of an existing Merchant Category entry (`PUT /api/merchant-categories`). */
@Serializable
data class MerchantCategoryRequest(val merchant: String, val categoryId: Long)
