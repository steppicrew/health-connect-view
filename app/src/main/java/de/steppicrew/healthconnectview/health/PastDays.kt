package de.steppicrew.healthconnectview.health

import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.aggregate.AggregationResultGroupedByPeriod
import androidx.health.connect.client.records.metadata.DataOrigin
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.ConcurrentHashMap

/**
 * How the app reads, as chosen in the settings. Set at start and on every change, like
 * `Units`; read wherever a read is decided.
 */
object ReadPolicy {
    /**
     * Keep the daily totals of past days in memory while the app is open ([PastDays]). Off by
     * default: it keeps numbers between screens, which the person decides on (roadmap #86).
     */
    @Volatile
    var keepPastDays: Boolean = false
        set(value) {
            field = value
            if (!value) PastDays.clear()
        }

    /** Leave out the reads that cost most and matter least; see the settings text. */
    @Volatile
    var fewerReads: Boolean = false
}

/**
 * Daily totals of days already over, held in memory while the app is open, so that the next
 * screen, a step back by a day or the way back to the dashboard reads only the days it has not
 * seen -- in practice today.
 *
 * A year of daily totals is twelve or thirteen calls to Health Connect, and the dashboard asks
 * for one per tile with a goal or a calendar, again on every return after 30 s: 268 calls for
 * a full load of 37 tiles on the owner's phone (01.12.2026), against Health Connect's quota of
 * 2,000 in 15 minutes. A user on Android 13 ran out of it.
 *
 * Per metric set and writer filter, per day; a day with no bucket is kept as having none.
 * Today is never kept, since it is still growing. Everything is dropped when the app leaves the
 * foreground, when permissions change and when the setting is turned off: numbers only, in
 * memory only, never written anywhere. A day synced late from a watch shows once the app has
 * been left and opened again.
 */
object PastDays {
    private data class Key(val metrics: Set<AggregateMetric<*>>, val origins: Set<DataOrigin>)

    /** A day as Health Connect answered it: its bucket, or null where it returned none. */
    private class Day(val bucket: AggregationResultGroupedByPeriod?)

    private val days = ConcurrentHashMap<Key, ConcurrentHashMap<LocalDate, Day>>()

    fun clear() {
        days.clear()
    }

    /**
     * Daily buckets for [start]-[end] (local midnights) from what is kept, with [fetch] asked
     * for each run of days missing: from a day before the run, whose bucket is dropped, since
     * Health Connect computes a request's first bucket differently from the same bucket inside
     * a longer one (see [AggregationPiece]).
     */
    suspend fun daily(
        metrics: Set<AggregateMetric<*>>,
        origins: Set<DataOrigin>,
        start: LocalDateTime,
        end: LocalDateTime,
        today: LocalDate,
        fetch: suspend (from: LocalDateTime, to: LocalDateTime) -> List<AggregationResultGroupedByPeriod>,
    ): List<AggregationResultGroupedByPeriod> {
        val kept = days.getOrPut(Key(metrics, origins)) { ConcurrentHashMap() }
        val wanted = dayRange(start.toLocalDate(), end.toLocalDate())
        val fresh = mutableMapOf<LocalDate, AggregationResultGroupedByPeriod>()
        for (run in missingRuns(wanted) { day -> day < today && kept.containsKey(day) }) {
            val runStart = run.first()
            val runEnd = run.last().plusDays(1)
            val buckets = fetch(runStart.minusDays(1).atStartOfDay(), runEnd.atStartOfDay())
                .filter { it.startTime.toLocalDate() in run }
            buckets.forEach { fresh[it.startTime.toLocalDate()] = it }
            run.filter { it < today }.forEach { day -> kept[day] = Day(fresh[day]) }
        }
        return wanted.mapNotNull { day ->
            fresh[day] ?: kept[day]?.bucket
        }
    }

    /** Whether [start]-[end] can be answered day by day: both local midnights, a day apart or more. */
    fun fits(start: LocalDateTime, end: LocalDateTime): Boolean =
        start.toLocalTime() == LocalTime.MIDNIGHT && end.toLocalTime() == LocalTime.MIDNIGHT && start < end
}

/** The days from [first] up to, not including, [end]. */
internal fun dayRange(first: LocalDate, end: LocalDate): List<LocalDate> =
    generateSequence(first) { it.plusDays(1) }.takeWhile { it < end }.toList()

/** The runs of consecutive [days] that [have] does not cover, in order. */
internal fun missingRuns(days: List<LocalDate>, have: (LocalDate) -> Boolean): List<List<LocalDate>> {
    val runs = mutableListOf<List<LocalDate>>()
    var current = mutableListOf<LocalDate>()
    for (day in days) {
        if (have(day)) {
            if (current.isNotEmpty()) runs += current
            current = mutableListOf()
        } else {
            current += day
        }
    }
    if (current.isNotEmpty()) runs += current
    return runs
}
