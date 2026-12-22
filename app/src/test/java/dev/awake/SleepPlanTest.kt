package dev.awake

import org.junit.Assert.assertEquals
import org.junit.Test

class SleepPlanTest {
    private fun plan(timeout: Long, warn: Long) = SleepPlan(100_000, timeout * 1000, warn * 1000)
        .run { listOf(holdUntil, lookAt, dimAt, sleepAt).map { ((it - 100_000) / 1000).toInt() } }

    @Test fun dimsForTheLastSecondsOfTheTimeout() = assertEquals(listOf(0, 2, 5, 15), plan(15, 10))
    @Test fun longTimeout() = assertEquals(listOf(0, 107, 110, 120), plan(120, 10))
    /** Timeout too short for the look and the warning: held on just long enough to fit them in. */
    @Test fun shortTimeout() = assertEquals(listOf(3, 0, 3, 18), plan(15, 15))
}
