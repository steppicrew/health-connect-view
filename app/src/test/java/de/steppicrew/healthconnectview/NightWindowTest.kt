package de.steppicrew.healthconnectview

import de.steppicrew.healthconnectview.health.Session
import de.steppicrew.healthconnectview.health.nightWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class NightWindowTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val day = LocalDate.of(2026, 12, 2)

    private fun at(date: LocalDate, time: String): Instant = date.atTime(LocalTime.parse(time)).atZone(zone).toInstant()
    private fun sleep(start: Instant, end: Instant, origin: String = "watch") =
        Session(start = start, end = end, title = null, kind = Session.Kind.SLEEP, origin = origin)

    @Test
    fun `the night ending that morning, an hour either side`() {
        val night = sleep(at(day.minusDays(1), "22:08"), at(day, "05:55"))
        val window = nightWindow(day, listOf(night), zone)
        assertTrue(window.fromSleep)
        assertEquals(at(day.minusDays(1), "21:08"), window.start)
        assertEquals(at(day, "06:55"), window.end)
    }

    @Test
    fun `a nap the same afternoon does not replace the night`() {
        val night = sleep(at(day.minusDays(1), "23:00"), at(day, "06:30"))
        val nap = sleep(at(day, "14:00"), at(day, "14:40"))
        val window = nightWindow(day, listOf(nap, night), zone)
        assertEquals(at(day.minusDays(1), "23:00"), window.sleepStart)
        assertEquals(at(day, "06:30"), window.sleepEnd)
    }

    @Test
    fun `a longer sleep by day does not replace the night`() {
        // The owner's phone, 05.12.2026: a ten-hour session in the daytime beside the real night.
        val night = sleep(at(day.minusDays(1), "22:44"), at(day, "05:55"))
        val daytime = sleep(at(day, "09:14"), at(day, "19:18"), "phone")
        val window = nightWindow(day, listOf(daytime, night), zone)
        assertEquals(at(day.minusDays(1), "22:44"), window.sleepStart)
        assertEquals(at(day, "05:55"), window.sleepEnd)
    }

    @Test
    fun `someone sleeping by day gets that sleep`() {
        val shift = sleep(at(day, "08:30"), at(day, "15:30"))
        val window = nightWindow(day, listOf(shift), zone)
        assertEquals(at(day, "08:30"), window.sleepStart)
    }

    @Test
    fun `two writers' copies of one night are joined`() {
        // A user's night: a watch's app and a sleep app, four minutes apart at the end.
        val watch = sleep(at(day.minusDays(1), "22:18"), at(day, "06:03"), "watch")
        val phone = sleep(at(day.minusDays(1), "21:50"), at(day, "06:07"), "phone")
        val window = nightWindow(day, listOf(watch, phone), zone)
        assertEquals(at(day.minusDays(1), "21:50"), window.sleepStart)
        assertEquals(at(day, "06:07"), window.sleepEnd)
    }

    @Test
    fun `the night before is not this day's`() {
        val earlier = sleep(at(day.minusDays(2), "23:00"), at(day.minusDays(1), "07:00"))
        assertFalse(nightWindow(day, listOf(earlier), zone).fromSleep)
    }

    @Test
    fun `without sleep, the evening before at six to noon`() {
        val window = nightWindow(day, emptyList(), zone)
        assertFalse(window.fromSleep)
        assertEquals(at(day.minusDays(1), "18:00"), window.start)
        assertEquals(at(day, "12:00"), window.end)
    }
}
