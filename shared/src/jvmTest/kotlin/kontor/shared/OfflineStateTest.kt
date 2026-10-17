package kontor.shared

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class OfflineStateTest {
    private val at = Instant.fromEpochSeconds(1_760_000_000)

    @Test
    fun dataIsLoadedWhileOnlineAndStaleWithItsTimeWhileOffline() {
        assertEquals(DataState.Loaded("x"), dataState(CacheValue("x", at), online = true, loading = false))
        assertEquals(DataState.Loaded("x"), dataState(CacheValue("x", at), online = true, loading = true))
        assertEquals(DataState.Stale("x", at), dataState(CacheValue("x", at), online = false, loading = false))
    }

    @Test
    fun withoutDataItIsLoadingUntilTheFetchEndsThenUnavailable() {
        assertEquals(DataState.Loading, dataState<String>(null, online = true, loading = true))
        assertEquals(DataState.Unavailable, dataState<String>(null, online = true, loading = false))
        assertEquals(DataState.Unavailable, dataState<String>(null, online = false, loading = false))
    }

    @Test
    fun anyFailureTakesTheAppOfflineAndAnySuccessBringsItBack() {
        val online = Connectivity()
        assertTrue(online.online)
        val offline = online.failed()
        assertFalse(offline.online)
        assertTrue(offline.succeeded().online)
    }

    @Test
    fun onlyTheStepFromOfflineToOnlineCountsAsRecovery() {
        val online = Connectivity()
        val offline = online.failed()
        assertTrue(offline.recoveredBy(offline.succeeded()))
        assertFalse(online.recoveredBy(online.succeeded()))
        assertFalse(offline.recoveredBy(offline.failed()))
        assertFalse(online.recoveredBy(online.failed()))
    }

    @Test
    fun retriesQuickerWhileOfflineThanItChecksWhileOnline() {
        assertTrue(Connectivity().failed().nextCheckAfterMillis < Connectivity().nextCheckAfterMillis)
    }

    private val berlin = TimeZone.of("Europe/Berlin")

    // 2026-10-17 12:34:56 Berlin (CEST, UTC+2) = 10:34:56 UTC
    private val now = Instant.parse("2026-10-17T10:34:56Z")

    @Test
    fun timeOfTodayIsShownAsHoursAndMinutesOnly() {
        assertEquals("Offline – Stand: 09:05", offlineMarker(Instant.parse("2026-10-17T07:05:30Z"), now, berlin))
    }

    @Test
    fun earlierDaysIncludeTheDateAndOtherYearsTheYear() {
        assertEquals("Offline – Stand: 15.10. 23:30", offlineMarker(Instant.parse("2026-10-15T21:30:00Z"), now, berlin))
        assertEquals("Offline – Stand: 31.12.2025 08:00", offlineMarker(Instant.parse("2025-12-31T07:00:00Z"), now, berlin))
    }

    @Test
    fun theDayIsJudgedInTheGivenTimeZoneNotUtc() {
        // 22:30 UTC on the 16th is 00:30 on the 17th in Berlin: today.
        assertEquals("Offline – Stand: 00:30", offlineMarker(Instant.parse("2026-10-16T22:30:00Z"), now, berlin))
    }
}
