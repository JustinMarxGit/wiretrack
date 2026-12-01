package io.github.justinmarxgit.wiretrack

import io.github.justinmarxgit.wiretrack.data.Alerts
import io.github.justinmarxgit.wiretrack.data.NotifySettings
import io.github.justinmarxgit.wiretrack.data.QuietHours
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class QuietHoursTest {
    private val zone = ZoneId.of("Africa/Johannesburg")
    // 2026-12-07 is a Monday
    private fun at(day: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, 6 + day, h, m, 0, 0, zone)

    @Test
    fun overnightBelongsToTheDayItStarts() {
        val weekdays = QuietHours(on = true, start = "19:00", end = "07:00", days = listOf(1, 2, 3, 4, 5))
        assertTrue(Alerts.quiet(weekdays, at(1, 21)))        // Monday evening
        assertTrue(Alerts.quiet(weekdays, at(2, 6, 59)))     // Tuesday early: Monday's night
        assertFalse(Alerts.quiet(weekdays, at(2, 7)))        // Tuesday 07:00: over
        assertFalse(Alerts.quiet(weekdays, at(1, 6)))        // Monday early: Sunday's night, Sunday not chosen
        assertTrue(Alerts.quiet(weekdays, at(6, 6)))         // Saturday early: Friday's night
        assertFalse(Alerts.quiet(weekdays, at(6, 20)))       // Saturday evening: not chosen
        assertFalse(Alerts.quiet(weekdays.copy(on = false), at(1, 21)))
    }

    @Test
    fun sameDaySpan() {
        val lunch = QuietHours(on = true, start = "12:00", end = "13:00", days = listOf(7))
        assertTrue(Alerts.quiet(lunch, at(7, 12, 30)))
        assertFalse(Alerts.quiet(lunch, at(7, 13)))
        assertFalse(Alerts.quiet(lunch, at(6, 12, 30)))
    }

    @Test
    fun pausing() {
        val now = at(1, 10)
        assertTrue(Alerts.paused(NotifySettings(pausedUntil = now.plusHours(1).toOffsetDateTime().toString()), now))
        assertFalse(Alerts.paused(NotifySettings(pausedUntil = now.minusMinutes(1).toOffsetDateTime().toString()), now))
        assertFalse(Alerts.paused(NotifySettings(), now))
    }
}
