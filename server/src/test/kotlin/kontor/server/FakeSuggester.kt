package kontor.server

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A [CategorySuggester] that answers from a script and logs every call it receives. */
class FakeSuggester : CategorySuggester {
    data class Call(val merchant: String, val categoryNames: List<String>)

    val calls = CopyOnWriteArrayList<Call>()
    private val answers = ConcurrentHashMap<String, String>()

    /** While set, every call fails with it: the Suggester is unreachable. */
    @Volatile
    var failure: Exception? = null

    /** While set, a call waits (after being logged) until the latch is released: a slow model. */
    @Volatile
    var gate: CountDownLatch? = null

    /** Scripts the answer for [merchant]; any Merchant without one is "unknown". */
    fun answer(merchant: String, category: String) {
        answers[merchant] = category
    }

    fun callsFor(merchant: String) = calls.count { it.merchant == merchant }

    override fun suggest(merchant: String, categoryNames: List<String>): String {
        calls += Call(merchant, categoryNames)
        gate?.await(10, TimeUnit.SECONDS)
        failure?.let { throw it }
        return answers[merchant] ?: SUGGESTION_UNKNOWN
    }
}
