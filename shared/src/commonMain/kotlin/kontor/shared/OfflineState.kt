package kontor.shared

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** A decoded value together with when the server delivered it. */
data class CacheValue<out T>(val value: T, val savedAt: Instant)

/** What a screen shows for one read request. */
sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>

    /** Fresh data: the server is reachable. */
    data class Loaded<T>(val value: T) : DataState<T>

    /** The server is unreachable; this is the last data it delivered, at [since]. */
    data class Stale<T>(val value: T, val since: Instant) : DataState<T>

    /** Nothing to show: never loaded and the request failed (or the server is unreachable). */
    data object Unavailable : DataState<Nothing>
}

fun <T> dataState(data: CacheValue<T>?, online: Boolean, loading: Boolean): DataState<T> = when {
    data != null && online -> DataState.Loaded(data.value)
    data != null -> DataState.Stale(data.value, data.savedAt)
    loading -> DataState.Loading
    else -> DataState.Unavailable
}

/**
 * Whether the server was reachable the last time we tried. Every request, and a periodic check,
 * reports into it. Starts optimistic: edits stay enabled until something actually fails.
 */
data class Connectivity(val online: Boolean = true) {
    fun succeeded() = copy(online = true)
    fun failed() = copy(online = false)

    /** Going from offline to online is the moment to refresh everything. */
    fun recoveredBy(next: Connectivity) = !online && next.online

    /** When to check the server again: soon while offline, rarely while online. */
    val nextCheckAfterMillis: Long get() = if (online) 30_000 else 10_000
}

/** "Offline – Stand: 14:32" (today), "Offline – Stand: 15.10. 14:32", or with the year for other years. */
fun offlineMarker(since: Instant, now: Instant, zone: TimeZone): String {
    val t = since.toLocalDateTime(zone)
    val today: LocalDate = now.toLocalDateTime(zone).date
    val time = "${t.hour.pad()}:${t.minute.pad()}"
    val stand = when {
        t.date == today -> time
        t.year == today.year -> "${t.day.pad()}.${(t.month.ordinal + 1).pad()}. $time"
        else -> "${t.day.pad()}.${(t.month.ordinal + 1).pad()}.${t.year} $time"
    }
    return "Offline – Stand: $stand"
}

private fun Int.pad() = toString().padStart(2, '0')
