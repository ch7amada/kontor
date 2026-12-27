package kontor.core

import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/** States of a `processed_email` row. */
enum class EmailState { PENDING, EXTRACTED, IN_REVIEW, DISMISSED }

/** The Category a new Transaction of [merchant] starts with: its Merchant Category, or null (uncategorized). */
internal fun SqlSession.categoryForMerchant(merchant: String): Long? =
    query("SELECT category_id FROM merchant_category WHERE merchant = ?", merchant) { it.getLong(0) }.singleOrNull()

/** Makes [categoryId] the Merchant Category of [merchant] (exact string), replacing any earlier one. */
internal fun SqlSession.rememberMerchantCategory(merchant: String, categoryId: Long) {
    exec("INSERT OR REPLACE INTO merchant_category (merchant, category_id) VALUES (?, ?)", merchant, categoryId)
}

/** Gives every still-uncategorized Transaction of [merchant] (exact string) [categoryId], except Category Exceptions. */
internal fun SqlSession.categorizeUncategorizedMerchantTransactions(merchant: String, categoryId: Long): Int =
    update("UPDATE transaction_ SET category_id = ? WHERE merchant = ? AND category_id IS NULL AND category_exception = 0", categoryId, merchant)

/** Gives every still-uncategorized Transaction whose Merchant has a saved Merchant Category that Category, except Category Exceptions. */
internal fun SqlSession.applySavedMerchantCategories(): Int =
    update(
        "UPDATE transaction_ SET category_id = (" +
            "SELECT category_id FROM merchant_category WHERE merchant_category.merchant = transaction_.merchant" +
            ") WHERE category_id IS NULL AND category_exception = 0 AND EXISTS (" +
            "SELECT 1 FROM merchant_category WHERE merchant_category.merchant = transaction_.merchant" +
            ")",
    )

/**
 * Applies an extracted email: creates its Transactions, records its Balance and marks the email
 * [EmailState.EXTRACTED]. Runs inside the caller's database transaction so it is all-or-nothing.
 * After the Balance is recorded the Gap check runs (see [reconcileGaps]).
 */
internal fun SqlSession.applyExtraction(
    emailId: Long,
    accountId: Long,
    date: LocalDate,
    extraction: Extraction.Readable,
    now: Instant,
) {
    extraction.lines.forEach { line ->
        val merchantCategory = categoryForMerchant(line.merchant)
        insert(
            "INSERT INTO transaction_ (account_id, date, amount_cents, merchant, origin, created_at, email_id, category_id) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            accountId,
            date.toString(),
            line.cents,
            line.merchant,
            Origin.EMAIL.name,
            now.toString(),
            emailId,
            merchantCategory,
        )
    }
    insert(
        "INSERT INTO balance_snapshot (account_id, date, cents, email_id, booked_cents) VALUES (?, ?, ?, ?, ?)",
        accountId,
        date.toString(),
        extraction.balanceCents,
        emailId,
        extraction.lines.sumOf { it.cents },
    )
    reconcileGaps(accountId, now)
    setEmailState(emailId, EmailState.EXTRACTED)
}

internal fun SqlSession.setEmailState(emailId: Long, state: EmailState) {
    update("UPDATE processed_email SET state = ? WHERE id = ?", state.name, emailId)
}
