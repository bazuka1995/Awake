package dev.awake

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** Sunrise and sunset schedules on the days the clocks change (Sydney, 2026: forward 4 October, back 5 April). */
class SchedulerTest {
    private val lat = -33.87
    private val lon = 151.21
    private val before = TimeZone.getDefault()
    @Before fun sydney() = TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))
    @After fun restore() = TimeZone.setDefault(before)

    private fun at(month: Int, day: Int, h: Int, m: Int) = Calendar.getInstance().apply { clear(); set(2026, month, day, h, m) }
    private val night = Schedule("n", "Night", end = Trigger(TriggerKind.SUNRISE))
    private fun active(month: Int, day: Int, h: Int, m: Int) = Scheduler.isActive(night, at(month, day, h, m).timeInMillis, lat, lon, 0)

    @Test fun clocksForward() { // sunrise about 6:29, new time
        assertTrue(active(Calendar.OCTOBER, 4, 6, 10))
        assertFalse(active(Calendar.OCTOBER, 4, 6, 50))
    }

    @Test fun clocksBack() { // sunrise about 6:09, new time
        assertTrue(active(Calendar.APRIL, 5, 5, 50))
        assertFalse(active(Calendar.APRIL, 5, 6, 30))
    }

    @Test fun ordinaryNight() { // sunrise about 5:42, sunset about 20:05
        assertTrue(active(Calendar.DECEMBER, 20, 5, 20))
        assertFalse(active(Calendar.DECEMBER, 20, 6, 0))
        assertFalse(active(Calendar.DECEMBER, 20, 19, 45))
        assertTrue(active(Calendar.DECEMBER, 20, 20, 25))
    }

    @Test fun sameSunriseAllDay() {
        assertEquals(Sun.times(at(Calendar.OCTOBER, 4, 12, 0), lat, lon), Sun.times(at(Calendar.OCTOBER, 4, 0, 30), lat, lon))
    }
}
