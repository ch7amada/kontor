package kontor.server

import kontor.shared.Origin
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/**
 * Applies an extracted email: creates its Transactions, records its Balance and marks the email
 * [EmailState.EXTRACTED]. Runs inside the caller's database transaction so it is all-or-nothing.
 * After the Balance is recorded the Gap check runs (see [checkGaps]).
 * A Transaction whose Merchant has no Merchant Category is queued for a Category Suggestion only if [queueSuggestions].
 */
internal fun JdbcTransaction.applyExtraction(
    emailId: Long,
    accountId: Long,
    date: LocalDate,
    extraction: Extraction.Readable,
    now: Instant,
    queueSuggestions: Boolean,
) {
    extraction.lines.forEach { line ->
        val merchantCategory = categoryForMerchant(line.merchant)
        Transactions.insert {
            it[Transactions.accountId] = accountId
            it[Transactions.date] = date.toString()
            it[amountCents] = line.cents
            it[merchant] = line.merchant
            it[origin] = Origin.EMAIL.name
            it[createdAt] = now.toString()
            it[Transactions.emailId] = emailId
            it[categoryId] = merchantCategory
            it[suggestion] = if (merchantCategory == null && queueSuggestions) SUGGESTION_PENDING else null
        }
    }
    BalanceSnapshots.insert {
        it[BalanceSnapshots.accountId] = accountId
        it[BalanceSnapshots.date] = date.toString()
        it[cents] = extraction.balanceCents
        it[BalanceSnapshots.emailId] = emailId
        it[bookedCents] = extraction.lines.sumOf { line -> line.cents }
    }
    checkGaps(accountId, emailId, now)
    setState(emailId, EmailState.EXTRACTED)
}

internal fun JdbcTransaction.setState(emailId: Long, state: EmailState) {
    ProcessedEmails.update({ ProcessedEmails.id eq emailId }) { it[ProcessedEmails.state] = state.name }
}
