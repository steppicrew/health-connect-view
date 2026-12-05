package de.steppicrew.healthconnectview.health

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * The stretch a night view of [day] shows: the night that ended that morning.
 *
 * [sleepStart]/[sleepEnd] are the night as recorded, null where no sleep was found and the
 * window is the fixed [FALLBACK_START] to [FALLBACK_END] instead.
 */
data class NightWindow(
    val start: Instant,
    val end: Instant,
    val sleepStart: Instant?,
    val sleepEnd: Instant?,
) {
    val fromSleep: Boolean get() = sleepStart != null
}

/**
 * The night credited to [day], from [sleeps]: of the sleeps ending that day the one with the
 * most time between midnight and [CORE_END] -- the night -- or, where none has any, the
 * longest, for someone who sleeps by day. Together with every other sleep overlapping it,
 * which is the same night from another writer, or the same writer's night in two parts. An
 * hour either side, for the readings just before falling asleep and after waking.
 *
 * Not simply the longest: on the owner's phone a ten-hour sleep session from 09:14 to 19:18
 * (05.12.2026) beat the real night of seven, and the night view showed the day.
 *
 * Without a sleep ending that day, the evening before at 18:00 to noon: a window that holds
 * most nights, so a night with no sleep record still shows its readings rather than nothing.
 */
fun nightWindow(day: LocalDate, sleeps: List<Session>, zone: ZoneId): NightWindow {
    val night = mainNight(day, sleeps, zone)
        ?: return NightWindow(
            start = day.minusDays(1).atTime(FALLBACK_START).atZone(zone).toInstant(),
            end = day.atTime(FALLBACK_END).atZone(zone).toInstant(),
            sleepStart = null,
            sleepEnd = null,
        )
    return NightWindow(night.start.minus(NIGHT_MARGIN), night.endInclusive.plus(NIGHT_MARGIN), night.start, night.endInclusive)
}

/**
 * The night credited to [day], as recorded, or null where no sleep ends that day: the choice
 * [nightWindow] describes, without its margin. Shared with the nightly HRV, so the figure
 * above a night view is taken from the night the chart shows.
 */
fun mainNight(day: LocalDate, sleeps: List<Session>, zone: ZoneId): ClosedRange<Instant>? {
    val nights = sleeps.filter { it.kind == Session.Kind.SLEEP && it.endDay(zone) == day }
    val coreStart = day.atStartOfDay(zone).toInstant()
    val coreEnd = day.atTime(CORE_END).atZone(zone).toInstant()
    fun core(sleep: Session): Duration {
        val from = maxOf(sleep.start, coreStart)
        val until = minOf(sleep.end, coreEnd)
        return if (until > from) Duration.between(from, until) else Duration.ZERO
    }
    val main = nights.filter { core(it) > Duration.ZERO }.maxByOrNull(::core)
        ?: nights.maxByOrNull { Duration.between(it.start, it.end) }
        ?: return null
    // Grown until nothing more joins: a second writer's copy can reach past the first one's.
    var start = main.start
    var end = main.end
    var grown = true
    while (grown) {
        grown = false
        for (sleep in sleeps) {
            if (sleep.kind != Session.Kind.SLEEP || sleep.end < start || sleep.start > end) continue
            if (sleep.start < start) { start = sleep.start; grown = true }
            if (sleep.end > end) { end = sleep.end; grown = true }
        }
    }
    return start..end
}

/** Where to look for the sleeps [nightWindow] needs: from the noon before [day] to its end. */
fun nightSearch(day: LocalDate, zone: ZoneId): ClosedRange<Instant> =
    day.minusDays(1).atTime(LocalTime.NOON).atZone(zone).toInstant()..day.plusDays(1).atStartOfDay(zone).toInstant()

val NIGHT_MARGIN: Duration = Duration.ofHours(1)
val FALLBACK_START: LocalTime = LocalTime.of(18, 0)
val FALLBACK_END: LocalTime = LocalTime.NOON

/** Midnight to this is the stretch a night is recognised by; see [nightWindow]. */
val CORE_END: LocalTime = LocalTime.of(6, 0)
