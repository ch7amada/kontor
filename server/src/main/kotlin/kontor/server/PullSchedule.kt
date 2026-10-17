package kontor.server

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * When the server Pulls by itself: once at startup, then whenever [interval] has passed on the clock.
 * [pollInterval] is how often the clock is looked at.
 */
class PullSchedule(
    val interval: Duration = 15.minutes,
    val pollInterval: Duration = 10.seconds,
)
