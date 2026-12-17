package de.steppicrew.healthconnectview.debug

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Debug only: this app as the lone writer of nights and workouts, with every record stamped
 * +00:00 while the phone runs on another clock -- the case of a watch's app on 16.12.2026.
 *
 *   adb shell am start -n <pkg>/de.steppicrew.healthconnectview.debug.SeedActivity -e utcDay 2026-12-16
 *
 * Deletes this app's own nights and workouts for the 100 days before now, writes one night per
 * day stamped +00:00, and on [day] four step records, three in its first local hour: 114, 60
 * and 22 steps, then 1,000 at noon. Correct total for the day: 1,196; drawn on GMT: 1,000.
 * Emulator only -- it writes to the device's real Health Connect store.
 */
object UtcClockSeeder {
    suspend fun seed(context: Context, day: LocalDate) {
        val client = HealthConnectClient.getOrCreate(context)
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val reach = TimeRangeFilter.between(now.minusSeconds(REACH_DAYS * DAY_SECONDS), now)
        client.deleteRecords(SleepSessionRecord::class, reach)
        client.deleteRecords(ExerciseSessionRecord::class, reach)
        client.deleteRecords(StepsRecord::class, TimeRangeFilter.between(day.atStartOfDay(zone).minusDays(1).toInstant(), day.plusDays(2).atStartOfDay(zone).toInstant()))

        val utc = ZoneOffset.UTC
        fun metadata() = Metadata.activelyRecorded(Device(type = Device.TYPE_WATCH))
        val today = LocalDate.now(zone)
        val nights = (1..NIGHTS).mapNotNull { back ->
            val morning = today.minusDays(back.toLong())
            val end = morning.atTime(LocalTime.of(6, 30)).atZone(zone).toInstant()
            SleepSessionRecord(
                startTime = end.minusSeconds(NIGHT_SECONDS), startZoneOffset = utc,
                endTime = end, endZoneOffset = utc, metadata = metadata(),
            )
        }
        val steps = listOf(LocalTime.of(0, 20) to 114L, LocalTime.of(0, 30) to 60L, LocalTime.of(0, 50) to 22L, LocalTime.of(12, 0) to 1000L)
            .map { (time, count) ->
                val start = day.atTime(time).atZone(zone).toInstant()
                StepsRecord(
                    startTime = start, startZoneOffset = utc, endTime = start.plusSeconds(SLOT_SECONDS),
                    endZoneOffset = utc, count = count, metadata = metadata(),
                )
            }
        client.insertRecords(nights)
        client.insertRecords(steps)
    }

    private const val REACH_DAYS = 100L
    private const val NIGHTS = 60
    private const val DAY_SECONDS = 86_400L
    private const val NIGHT_SECONDS = 7L * 3600
    private const val SLOT_SECONDS = 600L
}
