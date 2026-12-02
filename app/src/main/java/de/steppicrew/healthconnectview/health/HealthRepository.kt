package de.steppicrew.healthconnectview.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.aggregate.AggregationResultGroupedByDuration
import androidx.health.connect.client.aggregate.AggregationResultGroupedByPeriod
import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import java.time.Period
import java.time.ZoneId
import kotlin.reflect.KClass
import de.steppicrew.healthconnectview.util.catching

/**
 * All Health Connect access goes through here.
 *
 * Reads and aggregates are deliberately separate entry points. Several apps may write the
 * same metric — a phone and a watch both recording steps, for instance — so raw records can
 * overlap. Summing them double-counts. [dailyTotals] delegates to Health Connect's own
 * aggregation, which applies data-origin priority and deduplicates; [read] is for display
 * only and its output must never be summed.
 */
class HealthRepository private constructor(
    private val context: Context,
    /** Answers shared within one load, or null to read every request; see [sharing]. */
    val sharedReads: SharedReads?,
) {
    constructor(context: Context) : this(context, null)

    private val client: HealthConnectClient by lazy { HealthConnectClient.getOrCreate(context) }

    /**
     * This repository with each request read once and its answer shared with everyone who
     * asks the same thing through it: one per load, so the next load reads afresh.
     * Permissions are never shared; they are re-read every time.
     */
    fun sharing(): HealthRepository = HealthRepository(context, SharedReads())

    /**
     * Every request to Health Connect, so that one place sees each of them: a refusal for
     * the app's quota is noted in [RateLimit] for the screens to explain, and passed on.
     */
    private suspend fun <R> call(kind: String = "other", request: suspend HealthConnectClient.() -> R): R = try {
        sharedReads?.noteCall()
        callsSent.incrementAndGet()
        CallTally.note(currentCoroutineContext(), kind)
        client.request()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e.isRateLimited()) RateLimit.noteRefused()
        throw e
    }

    /** [read] through [sharedReads] where there is one; [V] is what [key]'s request returns. */
    private suspend fun <V> ask(answers: SharedReads.() -> SharedReads.Answers<V>, key: Any, read: suspend () -> V): V {
        val shared = sharedReads ?: return read()
        return shared.answers().get(key, read)
    }

    /**
     * The permissions granted now, tried again after a pause where Health Connect refuses the
     * question, and the last answer this process had where it keeps refusing.
     *
     * Health Connect limits how often an app may ask anything, and over the limit it refuses
     * this question too. Read as "nothing granted", that put a padlock on every type in the
     * catalog -- seen on the owner's phone and in a screenshot run, 12.10.2026 -- and would
     * send someone to the system settings to grant what they had granted. A refusal is not an
     * answer, so the last real one stands in; with none yet, this throws.
     */
    suspend fun grantedPermissions(): Set<String> {
        // One answer for every part of a load that asks within a moment: a dashboard load
        // asked eleven times (01.12.2026), each a call against the quota. Far too short for a
        // change in the system settings to be missed.
        val recent = lastGranted
        if (recent != null && System.currentTimeMillis() - lastGrantedAt < PERMISSION_SHARE_MS) return recent
        var failure: Exception? = null
        for (attempt in 0 until PERMISSION_TRIES) {
            if (attempt > 0) delay(PERMISSION_RETRY_MS shl (attempt - 1))
            try {
                return withContext(Dispatchers.IO) { call("grantedPermissions") { permissionController.getGrantedPermissions() } }
                    .also { granted ->
                        // Days kept under other permissions may hold what is no longer readable.
                        if (lastGranted != null && granted != lastGranted) PastDays.clear()
                        lastGranted = granted
                        lastGrantedAt = System.currentTimeMillis()
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
        }
        return lastGranted ?: throw checkNotNull(failure)
    }

    suspend fun revokeAll() = withContext(Dispatchers.IO) {
        call("revokeAll") { permissionController.revokeAllPermissions() }
    }

    /**
     * Raw records, for display and inspection. Duplicates from different writing apps are
     * intentionally preserved — showing exactly what is stored is the point of this app.
     */
    suspend fun <T : Record> read(
        type: KClass<T>,
        range: TimeRangeFilter,
        maxRecords: Int = MAX_RECORDS,
        origins: Set<DataOrigin> = emptySet(),
    ): List<T> {
        if (sharedReads == null) return readNewest(type, range, maxRecords, origins)
        return ask({ records }, listOf("read", type, range, maxRecords, origins)) {
            readNewest(type, range, maxRecords, origins)
        }.map(type.java::cast)
    }

    private suspend fun <T : Record> readNewest(
        type: KClass<T>,
        range: TimeRangeFilter,
        maxRecords: Int,
        origins: Set<DataOrigin>,
    ): List<T> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<T>()
        var pageToken: String? = null
        do {
            val response = call("readNewest ${type.simpleName}") { readRecords(
                ReadRecordsRequest(
                    recordType = type,
                    timeRangeFilter = range,
                    dataOriginFilter = origins,
                    ascendingOrder = false,
                    // No more than the cap still needs: pages are a thousand, and a list
                    // capped at 500 came back with 626 or a full 1,000.
                    pageSize = minOf(PAGE_SIZE, maxRecords - collected.size),
                    pageToken = pageToken,
                ),
            ) }
            collected += response.records
            pageToken = response.pageToken
        } while (pageToken != null && collected.size < maxRecords)
        collected.take(maxRecords)
    }

    /**
     * Every record in the range, thinned to at most [limit] evenly spaced samples.
     *
     * [read] deliberately returns the *newest* records and stops at [MAX_RECORDS], which is
     * right for the record list but wrong for a chart: on a high-frequency type — heart rate
     * writes thousands of readings a week — the cap is reached within days, so a chart drawn
     * from it silently covers the last few days of a year-long range and looks like missing
     * history rather than a truncated read.
     *
     * Types with an aggregate metric never come here; their charts are built from
     * deduplicated daily buckets. This is for the instantaneous types that have no aggregate
     * (blood glucose, SpO2, respiratory rate and similar), where each record is a discrete
     * reading and thinning the series changes its resolution but not its shape or extent.
     *
     * Records are counted but not retained while paging, so memory stays bounded by [limit]
     * rather than by however much the range holds.
     */
    suspend fun <T : Record> readForChart(
        type: KClass<T>,
        range: TimeRangeFilter,
        limit: Int = CHART_POINTS,
        origins: Set<DataOrigin> = emptySet(),
        progress: PageProgress<in T>? = null,
    ): List<T> {
        if (sharedReads == null) return readThinned(type, range, limit, origins, progress)
        // Only the first asker sees the pages go by; the others wait for the result.
        return ask({ records }, listOf("chart", type, range, limit, origins)) {
            readThinned(type, range, limit, origins, progress)
        }.map(type.java::cast)
    }

    private suspend fun <T : Record> readThinned(
        type: KClass<T>,
        range: TimeRangeFilter,
        limit: Int,
        origins: Set<DataOrigin>,
        progress: PageProgress<in T>?,
    ): List<T> = withContext(Dispatchers.IO) {
        val kept = ArrayDeque<T>()
        var seen = 0
        // Keep every stride-th record, doubling the stride whenever the buffer fills. That
        // holds the sample evenly spread across the whole range in a single pass, without
        // knowing the total count up front.
        var stride = 1
        var pageToken: String? = null
        do {
            val response = call("readThinned ${type.simpleName}") { readRecords(
                ReadRecordsRequest(
                    recordType = type,
                    timeRangeFilter = range,
                    dataOriginFilter = origins,
                    ascendingOrder = true,
                    pageSize = PAGE_SIZE,
                    pageToken = pageToken,
                ),
            ) }
            response.records.forEach { record ->
                if (seen % stride == 0) kept.addLast(record)
                seen++
                if (kept.size > limit) {
                    // Drop every second kept record and sample half as often from here on,
                    // so the retained set stays evenly spaced over what has been read.
                    var index = 0
                    kept.retainAll { (index++) % 2 == 0 }
                    stride *= 2
                }
            }
            progress?.afterPage(range, response.records)
            pageToken = response.pageToken
        } while (pageToken != null)
        kept.toList()
    }

    /**
     * Every record in the range, oldest first, handed over one page at a time.
     *
     * For export, which needs the whole range rather than [read]'s newest [MAX_RECORDS]: a year
     * of heart rate is hundreds of thousands of samples. Pages are passed on and dropped, so
     * memory holds one page however long the range, and nothing is retained afterwards.
     */
    suspend fun <T : Record> forEachPage(
        type: KClass<T>,
        range: TimeRangeFilter,
        origins: Set<DataOrigin> = emptySet(),
        progress: PageProgress<in T>? = null,
        onPage: suspend (List<T>) -> Unit,
    ) = withContext(Dispatchers.IO) {
        var pageToken: String? = null
        do {
            val response = call("forEachPage ${type.simpleName}") { readRecords(
                ReadRecordsRequest(
                    recordType = type,
                    timeRangeFilter = range,
                    dataOriginFilter = origins,
                    ascendingOrder = true,
                    pageSize = PAGE_SIZE,
                    pageToken = pageToken,
                ),
            ) }
            onPage(response.records)
            progress?.afterPage(range, response.records)
            pageToken = response.pageToken
        } while (pageToken != null)
    }

    /**
     * True if this type has anything to show — a cheap catalog probe.
     *
     * Checks aggregation as well as raw records, because some types derive a value without
     * storing records: basal metabolic rate is computed from height and weight, so reading
     * records returns nothing while a daily total exists.
     */
    suspend fun <T : Record> hasData(
        type: KClass<T>,
        range: TimeRangeFilter,
        aggregateRange: TimeRangeFilter? = null,
        metric: AggregateMetric<*>? = null,
    ): Boolean = ask({ presence }, listOf("has", type, range, aggregateRange, metric)) {
        probe(type, range, aggregateRange, metric)
    }

    private suspend fun <T : Record> probe(
        type: KClass<T>,
        range: TimeRangeFilter,
        aggregateRange: TimeRangeFilter?,
        metric: AggregateMetric<*>?,
    ): Boolean = withContext(Dispatchers.IO) {
        val hasRecords = call("probe") { readRecords(
            ReadRecordsRequest(recordType = type, timeRangeFilter = range, pageSize = 1),
        ) }.records.isNotEmpty()

        if (hasRecords || metric == null || aggregateRange == null) {
            hasRecords
        } else {
            // A type Health Connect cannot aggregate here throws, and has nothing to show. A
            // refusal for the quota is no such answer: read as "false", it labelled the type
            // "No data recorded" for someone whose data was there (01.12.2026).
            catching { call("probe") { aggregate(AggregateRequest(setOf(metric), aggregateRange)) } }
                .onFailure { if (it.isRateLimited()) throw it }
                .map { it.contains(metric) }
                .getOrDefault(false)
        }
    }

    /** Deduplicated per-day buckets. The only legitimate source of totals. */
    suspend fun dailyTotals(
        metric: AggregateMetric<*>,
        range: TimeRangeFilter,
    ): List<AggregationResultGroupedByPeriod> = bucketedTotals(metric, range, Period.ofDays(1))

    /**
     * One deduplicated total for a range. A dashboard tile's headline number.
     *
     * Uses `aggregate()` rather than `aggregateGroupByPeriod()`: a tile needs a single figure,
     * and the grouped call would return one bucket to unwrap for no benefit. Returns null when
     * the range holds nothing, which the caller must keep distinct from a total of zero.
     */
    suspend fun total(
        metric: AggregateMetric<*>,
        range: TimeRangeFilter,
        origins: Set<DataOrigin> = emptySet(),
    ): Double? = totals(setOf(metric), range, origins)[metric]

    /**
     * Several deduplicated totals for one range in a single request, as [total] gives one.
     * A metric the range holds nothing for is absent from the map rather than zero.
     */
    suspend fun totals(
        metrics: Set<AggregateMetric<*>>,
        range: TimeRangeFilter,
        origins: Set<DataOrigin> = emptySet(),
    ): Map<AggregateMetric<*>, Double> = ask({ totals }, listOf("totals", metrics, range, origins)) {
        aggregate(metrics, range, origins)
    }

    private suspend fun aggregate(
        metrics: Set<AggregateMetric<*>>,
        range: TimeRangeFilter,
        origins: Set<DataOrigin>,
    ): Map<AggregateMetric<*>, Double> = withContext(Dispatchers.IO) {
        val result = call("aggregate") { aggregate(AggregateRequest(metrics, range, origins)) }
        metrics.mapNotNull { metric ->
            result[metric]?.let { numericAggregate(it, metric) }?.let { metric to it }
        }.toMap()
    }

    /**
     * Deduplicated buckets of an arbitrary width, for a span chart.
     *
     * [dailyTotals] is the day-width special case. A year of daily buckets would be 365
     * points on a phone-width chart, so wider spans group more coarsely.
     */
    suspend fun bucketedTotals(
        metric: AggregateMetric<*>,
        range: TimeRangeFilter,
        bucket: Period,
        origins: Set<DataOrigin> = emptySet(),
        /**
         * Extra metrics to fetch for the same buckets, such as a min and max to draw a
         * spread behind the mean. One request rather than three: the platform returns every
         * requested metric per bucket, and three passes over the same range would cost three
         * times the IPC to produce numbers that must line up bucket for bucket anyway.
         */
        also: Set<AggregateMetric<*>> = emptySet(),
    ): List<AggregationResultGroupedByPeriod> = ask({ periods }, listOf("periods", setOf(metric) + also, range, bucket, origins)) {
        withContext(Dispatchers.IO) {
            val metrics = setOf(metric) + also
            val start = range.localStartTime
            val end = range.localEndTime
            if (start != null && end != null && bucket == Period.ofDays(1) && ReadPolicy.keepPastDays && PastDays.fits(start, end)) {
                PastDays.daily(metrics, origins, start, end, LocalDate.now()) { from, to ->
                    periods(metrics, TimeRangeFilter.between(from, to), bucket, origins)
                }
            } else {
                periods(metrics, range, bucket, origins)
            }
        }
    }

    /** [bucketedTotals] from Health Connect: a long range as about a month per call. */
    private suspend fun periods(
        metrics: Set<AggregateMetric<*>>,
        range: TimeRangeFilter,
        bucket: Period,
        origins: Set<DataOrigin>,
    ): List<AggregationResultGroupedByPeriod> {
        val start = range.localStartTime
        val end = range.localEndTime
        val pieces = if (start != null && end != null) aggregationPieces(start, end, bucket) else null
        return if (pieces == null) {
            call("periods $bucket whole") { aggregateGroupByPeriod(AggregateGroupByPeriodRequest(metrics, range, bucket, origins)) }
        } else {
            // One after another: Health Connect answers them one at a time anyway, and
            // between two pieces another tile's call gets its turn.
            pieces.flatMap { piece ->
                call("periods $bucket piece") {
                    aggregateGroupByPeriod(
                        AggregateGroupByPeriodRequest(
                            metrics = metrics,
                            timeRangeFilter = TimeRangeFilter.between(piece.from, piece.to),
                            timeRangeSlicer = bucket,
                            dataOriginFilter = origins,
                        ),
                    )
                }.filter { it.startTime >= piece.keepFrom }
            }
        }
    }

    /**
     * Deduplicated buckets narrower than a day, for an intraday chart.
     *
     * Separate from [bucketedTotals] because Period cannot express a sub-day width, so a
     * single-day view sliced by Period.ofDays(1) collapses to one point no matter how many
     * records the day holds. This uses the duration-sliced request instead.
     *
     * Note this one takes an *instant* filter, unlike the period-sliced calls which require
     * LocalDateTime.
     */
    suspend fun intradayTotals(
        metric: AggregateMetric<*>,
        range: TimeRangeFilter,
        bucket: Duration,
        origins: Set<DataOrigin> = emptySet(),
    ): List<AggregationResultGroupedByDuration> = ask({ durations }, listOf("durations", metric, range, bucket, origins)) {
        withContext(Dispatchers.IO) {
            call("intradayTotals") { aggregateGroupByDuration(
                AggregateGroupByDurationRequest(
                    metrics = setOf(metric),
                    timeRangeFilter = range,
                    timeRangeSlicer = bucket,
                    dataOriginFilter = origins,
                ),
            ) }
        }
    }

    /**
     * One exercise session's route, read when the session is opened rather than with the list:
     * [ExerciseRouteResult.Data] with the standing permission, [ExerciseRouteResult.ConsentRequired]
     * without it -- then the system's per-session dialog can grant this one.
     */
    suspend fun routeOf(recordId: String): ExerciseRouteResult = withContext(Dispatchers.IO) {
        call("routeOf") { readRecord(ExerciseSessionRecord::class, recordId) }.record.exerciseRouteResult
    }

    /** The oldest record in [range], or null: one ascending page of one. */
    suspend fun <T : Record> oldest(
        type: KClass<T>,
        range: TimeRangeFilter,
        origins: Set<DataOrigin> = emptySet(),
    ): T? {
        if (sharedReads == null) return readOldest(type, range, origins)
        return ask({ oldest }, listOf("oldest", type, range, origins)) { readOldest(type, range, origins) }
            ?.let(type.java::cast)
    }

    private suspend fun <T : Record> readOldest(
        type: KClass<T>,
        range: TimeRangeFilter,
        origins: Set<DataOrigin>,
    ): T? = withContext(Dispatchers.IO) {
        call("readOldest ${type.simpleName}") { readRecords(
            ReadRecordsRequest(
                recordType = type,
                timeRangeFilter = range,
                dataOriginFilter = origins,
                ascendingOrder = true,
                pageSize = 1,
            ),
        ) }.records.firstOrNull()
    }

    /** One record by its id; throws where it is gone or not readable. */
    suspend fun <T : Record> readOne(type: KClass<T>, id: String): T = withContext(Dispatchers.IO) {
        call("readOne") { readRecord(type, id) }.record
    }

    /**
     * A token to ask [changedSince] later what was written or deleted for [types] after now.
     * One call. Kept in memory by its caller only: nothing about a change outlives the process.
     */
    suspend fun changesToken(types: Set<KClass<out Record>>): String = withContext(Dispatchers.IO) {
        call("changesToken") { getChangesToken(ChangesTokenRequest(types)) }
    }

    /**
     * The record types written since [token], and the token to ask from next time; [Changes.types]
     * is null where that cannot be told -- a deletion, which names no type, an expired token, or
     * more pages than reading everything would be worth. Each page is a call. The records in a
     * page are looked at for their type and dropped.
     */
    suspend fun changedSince(token: String): Changes = withContext(Dispatchers.IO) {
        val types = mutableSetOf<KClass<out Record>>()
        var next = token
        var pages = 0
        var more: Boolean
        do {
            val response = call("changes") { getChanges(next) }
            if (response.changesTokenExpired) return@withContext Changes(null, null)
            for (change in response.changes) {
                when (change) {
                    is UpsertionChange -> types += change.record::class
                    else -> return@withContext Changes(null, response.nextChangesToken)
                }
            }
            next = response.nextChangesToken
            more = response.hasMore
            pages++
        } while (more && pages < MAX_CHANGE_PAGES)
        if (more) Changes(null, next) else Changes(types, next)
    }

    /** What [changedSince] found: the types written, or null for "reload everything". */
    class Changes(val types: Set<KClass<out Record>>?, val next: String?)

    /** Which apps contributed to a range, so a total can be explained to the user. */
    suspend fun contributingApps(
        metric: AggregateMetric<*>,
        range: TimeRangeFilter,
    ): Set<String> = ask({ apps }, listOf("apps", metric, range)) {
        withContext(Dispatchers.IO) {
            call("contributingApps") { aggregate(AggregateRequest(setOf(metric), range)) }
                .dataOrigins
                .map { it.packageName }
                .toSet()
        }
    }

    companion object {
        /** Calls this process made to Health Connect, for logging; a count, never a value. */
        val callsSent = AtomicInteger()

        /** The last permissions Health Connect reported, for when it refuses to say; not health data. */
        @Volatile
        private var lastGranted: Set<String>? = null

        @Volatile
        private var lastGrantedAt = 0L
        private const val PERMISSION_SHARE_MS = 2_000L
        private const val PERMISSION_TRIES = 3
        private const val PERMISSION_RETRY_MS = 500L

        const val PAGE_SIZE = 1000

        /** Past this many pages of changes, reading everything is the cheaper answer to trust. */
        private const val MAX_CHANGE_PAGES = 10
        const val MAX_RECORDS = 5000

        /**
         * Records a detail screen lists. Nobody reads through 5,000 rows, and the list is for
         * inspecting what was stored, not for totals -- those come from aggregation. Separate
         * from [MAX_RECORDS], which bounds reads that feed sums.
         */
        const val LIST_RECORDS = 500

        /** Chart sample size. Far beyond the pixel width of any phone chart. */
        const val CHART_POINTS = 2000
        val DEFAULT_ZONE: ZoneId get() = ZoneId.systemDefault()
    }
}
