package de.steppicrew.healthconnectview.ui.dashboard

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import de.steppicrew.healthconnectview.health.resolveMaxHeartRate
import de.steppicrew.healthconnectview.ui.SharedDate
import de.steppicrew.healthconnectview.ui.active.readActive
import de.steppicrew.healthconnectview.settings.SettingsStore
import de.steppicrew.healthconnectview.health.readsHeatmap
import de.steppicrew.healthconnectview.health.calendarHeadline
import de.steppicrew.healthconnectview.health.readHeatmap
import de.steppicrew.healthconnectview.health.hrvWindow
import de.steppicrew.healthconnectview.health.recordsIn
import de.steppicrew.healthconnectview.dashboard.WEIGHT_TYPE
import de.steppicrew.healthconnectview.billing.Feature
import de.steppicrew.healthconnectview.billing.AppEntitlements
import de.steppicrew.healthconnectview.dashboard.TileColor
import de.steppicrew.healthconnectview.dashboard.TileFace
import de.steppicrew.healthconnectview.health.Span
import android.app.Application
import android.util.Log
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.MenstruationFlowRecord
import androidx.health.connect.client.records.MenstruationPeriodRecord
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import de.steppicrew.healthconnectview.dashboard.DashboardConfig
import androidx.health.connect.client.records.metadata.DataOrigin
import de.steppicrew.healthconnectview.dashboard.DashboardStore
import de.steppicrew.healthconnectview.dashboard.SourceStore
import de.steppicrew.healthconnectview.ui.insights.readInsights
import de.steppicrew.healthconnectview.ui.insights.insightTypes
import de.steppicrew.healthconnectview.dashboard.Tile
import de.steppicrew.healthconnectview.health.Availability
import de.steppicrew.healthconnectview.health.CYCLE_TILE_DAYS
import de.steppicrew.healthconnectview.health.CycleDay
import de.steppicrew.healthconnectview.health.CycleRecords
import kotlin.reflect.KClass
import androidx.health.connect.client.records.Record
import de.steppicrew.healthconnectview.health.CallTally
import de.steppicrew.healthconnectview.health.HealthRepository
import de.steppicrew.healthconnectview.health.ReadPolicy
import de.steppicrew.healthconnectview.health.cycleNow
import de.steppicrew.healthconnectview.health.mergeCycleDays
import de.steppicrew.healthconnectview.health.trendBefore
import de.steppicrew.healthconnectview.health.trendOf
import de.steppicrew.healthconnectview.health.TREND_DAYS
import de.steppicrew.healthconnectview.health.DailyReadings
import de.steppicrew.healthconnectview.health.currentStreak
import de.steppicrew.healthconnectview.health.resolveGoal
import de.steppicrew.healthconnectview.health.dailyActivities
import de.steppicrew.healthconnectview.health.dailyTotalsOf
import de.steppicrew.healthconnectview.health.Session
import de.steppicrew.healthconnectview.health.night
import de.steppicrew.healthconnectview.health.atLeast
import de.steppicrew.healthconnectview.health.dayTotalFilter
import de.steppicrew.healthconnectview.health.dayInstants
import de.steppicrew.healthconnectview.health.openTally
import de.steppicrew.healthconnectview.health.resolveAvailability
import de.steppicrew.healthconnectview.health.sessionsIn
import de.steppicrew.healthconnectview.ui.session.readingsDuring
import de.steppicrew.healthconnectview.dashboard.companionsOf
import de.steppicrew.healthconnectview.health.withMovement
import de.steppicrew.healthconnectview.registry.Point
import de.steppicrew.healthconnectview.registry.RecordRegistry
import de.steppicrew.healthconnectview.registry.RecordTypeSpec
import de.steppicrew.healthconnectview.registry.TileSpec
import de.steppicrew.healthconnectview.registry.ValueZones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import de.steppicrew.healthconnectview.registry.GlucoseUnit
import de.steppicrew.healthconnectview.registry.UnitSystem
import de.steppicrew.healthconnectview.registry.Units
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import de.steppicrew.healthconnectview.util.catching

/**
 * One point a day, the day's mean at its start: two writers copying one weigh-in agree to the
 * gram, and a curve through both copies would only draw the same point twice.
 */
internal fun dailyMeans(points: List<Point>): List<Point> {
    val zone = HealthRepository.DEFAULT_ZONE
    return points.groupBy { it.time.atZone(zone).toLocalDate() }
        .toSortedMap()
        .map { (day, readings) -> Point(day.atStartOfDay(zone).toInstant(), readings.map { it.value }.average()) }
}

class DashboardViewModel(
    application: Application,
    /**
     * Holds the day on screen across the process being killed in the background. The owner
     * opened a past day's tile, switched to another app, and Back from the restored detail
     * page landed on today: the state flow below started over while the back stack was
     * restored. Measured on the phone, 09.10.2026: `am_proc_died` for the app while cached.
     */
    private val saved: SavedStateHandle,
) : AndroidViewModel(application) {

    private val base = HealthRepository(application)

    /**
     * [base], or during a load the same with its answers shared, so tiles asking the same thing
     * -- a ring and a chart of one type, a chart's goal and a ring's streak -- read it once.
     */
    private var repository = base
    private val store = DashboardStore(application)
    private val sourceStore = SourceStore(application)
    private val settingsStore = SettingsStore(application)

    private val _state = MutableStateFlow(
        DashboardUiState(
            // After the process was killed the saved day comes back, to the whole app.
            date = run {
                saved.get<String>(KEY_DATE)?.let { catching { LocalDate.parse(it) }.getOrNull() }?.let(SharedDate::set)
                SharedDate.current
            },
        ),
    )
    val state: StateFlow<DashboardUiState> = _state.asStateFlow()

    private var config: DashboardConfig = DashboardConfig.DEFAULT

    /** Per-type source filter, shared with the full-screen view so the two agree. */
    private var sources: Map<String, String> = emptyMap()

    /**
     * The app to show where a tile has no per-type choice, or null for all sources.
     *
     * Applied per tile in [load], which falls back to all sources when the preferred app
     * wrote nothing for that type -- so preferring one app cannot empty a tile that has data.
     */
    private var preferred: String? = null

    /**
     * What the tiles currently on screen were loaded for, and when.
     *
     * Returning from a tile re-ran every read, so the dashboard blanked to placeholders and
     * refilled a second later -- on data that could not have changed in the time it takes to
     * look at one chart and press Back. The values are re-read whenever anything they depend
     * on differs, so this only ever suppresses a load that would produce the same answer.
     *
     * Deliberately in memory only: health values are never written to disk (see the app's
     * non-negotiables), and a cache that outlives the process would be exactly that.
     */
    private var cache: CacheKey? = null

    /**
     * The day the tiles on screen were read for. A reload of the same day keeps them while it
     * runs; another day's values must not stand under the new date, so a day step shows the
     * tiles loading instead.
     */
    private var tilesDate: LocalDate? = null

    /**
     * Everything a tile's value depends on. Permissions are part of it, so a grant made in
     * settings takes effect on return rather than waiting out the TTL.
     */
    private data class CacheKey(
        val date: LocalDate,
        val tiles: List<Tile>,
        val sources: Map<String, String>,
        val preferred: String?,
        val granted: Set<String>,
        val loadedAt: Long,
        /** Values are converted as they are read, so a change of units needs a fresh read. */
        val units: UnitSystem = Units.system,
        val glucose: GlucoseUnit = Units.glucose,
        /** Streaks and adaptive goals come and go with it, so a change must cost a reload. */
        val fewerReads: Boolean = ReadPolicy.fewerReads,
    ) {
        fun isFresh(now: Long, other: CacheKey): Boolean =
            sameInputs(other) && now - loadedAt < if (fewerReads) FEWER_READS_TTL_MS else CACHE_TTL_MS

        /** Everything the values depend on but the time: what reading only the changes needs. */
        fun sameInputs(other: CacheKey): Boolean =
            date == other.date &&
                tiles == other.tiles &&
                sources == other.sources &&
                preferred == other.preferred &&
                units == other.units &&
                glucose == other.glucose &&
                fewerReads == other.fewerReads &&
                granted == other.granted
    }

    /**
     * With "fewer requests": where Health Connect is to say what was written after the last
     * load, so the next one reads only that. In memory, for this screen; a token, not data.
     */
    private var changeToken: String? = null

    init {
        refresh()
        // The heart-rate tile's default bands follow the maximum heart rate, and the data's
        // peak takes seconds: found beside the tiles, never before them, and again when the
        // rule, the year of birth or the number changes.
        viewModelScope.launch {
            settingsStore.settings
                .map { Triple(it.maxRule, it.maxHeartRate, it.birthYear) }
                .distinctUntilChanged()
                .collectLatest { catching { repository.resolveMaxHeartRate(settingsStore.settings.first()) } }
        }
    }

    /** The load in flight, cancelled when a newer one starts. */
    private var loadJob: Job? = null

    /**
     * Reloads, replacing any load still running.
     *
     * `init` and the screen's first ON_RESUME both call this, a few milliseconds apart and
     * before either has filled the cache, so every cold start ran every read twice -- seen in
     * the load log as two identical lines. Cancelling the older load rather than skipping the
     * newer one means the latest inputs always win: a resume after a grant in settings must
     * not be swallowed by a load that started before it.
     */
    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val availability = resolveAvailability(getApplication())
            if (availability != Availability.Available) {
                _state.update { it.copy(availability = availability, loading = false) }
                return@launch
            }

            config = store.config.first()
            sources = catching { sourceStore.selections.first() }.getOrDefault(emptyMap())
            preferred = catching { sourceStore.preferred.first() }.getOrNull()
            loadTiles()
        }
    }

    private val _refreshing = MutableStateFlow(false)

    /** True while a reload the user asked for by pulling the page down is running. */
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /**
     * Reads everything again, cached or not: the user pulled the page down, most likely
     * because a sync has just brought something new that the cache cannot know about.
     */
    fun pullRefresh() {
        cache = null
        _refreshing.value = true
        refresh()
        val job = loadJob
        viewModelScope.launch {
            job?.join()
            _refreshing.value = false
        }
    }

    /**
     * Reads the tiles again, cancelling a read still running, as [refresh] does: two loads
     * racing publish in the order they finish, not the order they started.
     */
    private fun reload() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch { loadTiles() }
    }

    /**
     * Changes a tile's goal and persists it. A goal of zero or less would make the ring
     * meaningless, so it clears the override rather than storing an unusable value. An
     * adaptive goal starts from it, kept above [floor] where one is given.
     */
    fun setGoal(typeName: String, goal: Double?, adaptive: Boolean = false, floor: Double? = null) {
        val sanitised = goal?.takeIf { it > 0.0 }
        config = config.withGoal(typeName, sanitised, adaptive, floor?.takeIf { adaptive && it > 0.0 })
        viewModelScope.launch { store.save(config) }
        reload()
    }

    /**
     * Changes a tile's colour zones and persists them. Null restores the type's defaults.
     */
    fun setZones(typeName: String, zones: ValueZones?) {
        config = config.withZones(typeName, zones?.takeIf { it.bounds.isNotEmpty() })
        viewModelScope.launch { store.save(config) }
        reload()
    }

    /** Sets the insights tile's chosen types, in order; empty shows the largest changes. */
    fun setInsightPicks(id: String, picks: List<String>) {
        config = config.withPicks(id, picks)
        val tile = config.tiles.firstOrNull { it.id == id }
        _state.update { state -> state.copy(insights = state.insights?.let { shown -> tile?.let { shown.copy(tile = it) } ?: shown }) }
        viewModelScope.launch { store.save(config) }
    }

    /**
     * Sets the overview tile's types, in order; empty goes back to the default ones. Read
     * again, unlike the insights tile's, which has every type's week already: the overview
     * reads only the types it lists.
     */
    fun setOverviewPicks(id: String, picks: List<String>) {
        config = config.withPicks(id, picks)
        viewModelScope.launch { store.save(config) }
        reload()
    }

    /** Sets a large tile's window and face, and persists them. */
    fun setOptions(
        id: String,
        span: Span,
        face: TileFace,
        companion: String? = null,
        calendarYear: Boolean = false,
        mean: Boolean = false,
    ) {
        config = config.withOptions(id, span, face, companion, calendarYear, mean)
        viewModelScope.launch { store.save(config) }
        reload()
    }

    /**
     * Sets a tile's colour and persists it. In place, like a resize: nothing read changes, so
     * a reload would only blank the tiles for the length of a read.
     */
    fun setColor(id: String, color: TileColor) {
        config = config.withColor(id, color)
        val after = config.tiles.firstOrNull { it.id == id }
        _state.update { state ->
            state.copy(
                tiles = withCurrentLayout(state.tiles),
                layout = config.tiles.map(Tile::id),
                // The insights and cycle tiles are kept apart from the type tiles, as for a resize.
                insights = state.insights?.let { shown -> after?.takeIf { it.isInsights }?.let { shown.copy(tile = it) } ?: shown },
                cycle = state.cycle?.let { shown -> after?.takeIf { it.isCycle }?.let { shown.copy(tile = it) } ?: shown },
                active = state.active?.let { shown -> after?.takeIf { it.isActive }?.let { shown.copy(tile = it) } ?: shown },
                overview = state.overview?.let { shown -> after?.takeIf { it.isOverview }?.let { shown.copy(tile = it) } ?: shown },
            )
        }
        viewModelScope.launch { store.save(config) }
    }

    /** Removes a tile and persists the layout. */
    fun removeTile(id: String) {
        config = config.without(id)
        viewModelScope.launch { store.save(config) }
        reload()
    }

    /**
     * Pins a type. A type already on the dashboard gets another tile only with Pro; the picker
     * offers it locked otherwise, so this refuses rather than trusting the caller. In front of
     * the tile [before], the first in view, so it does not land out of sight at the end.
     */
    fun addTile(typeName: String, before: String? = null) {
        // One insights, cycle and active-minutes tile: a second would repeat the same.
        if (typeName in SINGLE_TILES && config.has(typeName)) return
        if (config.has(typeName) && !AppEntitlements.current.pro.value.allows(Feature.TILE_REPEAT)) return
        config = config.adding(typeName, before)
        viewModelScope.launch { store.save(config) }
        reload()
    }

    /**
     * Moves a tile one place: the accessibility actions' way to reorder, where a drag is not
     * available.
     */
    fun moveTile(id: String, forward: Boolean) {
        val from = config.tiles.indexOfFirst { it.id == id }
        if (from < 0) return
        val moved = config.moved(from, if (forward) from + 1 else from - 1)
        if (moved !== config) reorder(moved.tiles.map { it.id })
    }

    /**
     * Puts the tiles in the order of [ids], as a drag leaves them, and persists it.
     *
     * In place, like a resize, and with no reload: the data does not change. Each move used
     * to save and reload, and a reload publishes the order it started with, so tapping "up"
     * a few times had a slow earlier reload land after a later one and send the tile back.
     */
    fun reorder(ids: List<String>) {
        val byId = config.tiles.associateBy { it.id }
        val ordered = ids.mapNotNull(byId::get)
        // Anything the caller did not name keeps its place at the end rather than vanishing.
        val reordered = DashboardConfig(ordered + config.tiles.filterNot { it.id in ids })
        if (reordered == config) return
        config = reordered
        _state.update { it.copy(tiles = withCurrentLayout(it.tiles), layout = config.tiles.map(Tile::id)) }
        viewModelScope.launch { store.save(config) }
    }

    /**
     * Steps a tile to its next size. The shown tiles are updated in place rather than
     * reloaded: nothing about the data changes, and a reload would blank every tile to a dash
     * for the length of a read just to make one of them bigger.
     */
    fun resizeTile(id: String) {
        val before = config.tiles.firstOrNull { it.id == id }
        config = config.resized(id)
        val after = config.tiles.firstOrNull { it.id == id }
        _state.update { state ->
            state.copy(
                tiles = withCurrentLayout(state.tiles),
                layout = config.tiles.map(Tile::id),
                // The insights tile is kept apart from the type tiles, so its size is set here.
                insights = state.insights?.let { shown -> after?.takeIf { it.isInsights }?.let { shown.copy(tile = it) } ?: shown },
                cycle = state.cycle?.let { shown -> after?.takeIf { it.isCycle }?.let { shown.copy(tile = it) } ?: shown },
                active = state.active?.let { shown -> after?.takeIf { it.isActive }?.let { shown.copy(tile = it) } ?: shown },
                overview = state.overview?.let { shown -> after?.takeIf { it.isOverview }?.let { shown.copy(tile = it) } ?: shown },
            )
        }
        viewModelScope.launch { store.save(config) }
        // Except where the size decides *what* is shown: a tile growing into its stored week,
        // or shrinking back to the day, needs that window read.
        if (before != null && after != null && showsWindow(before) != showsWindow(after)) reload()
    }

    /**
     * [tiles] with the sizes, colours and order the config holds now. A load reads the config
     * when it starts, so a tile resized, coloured or moved while it runs would otherwise snap
     * back when the load publishes.
     */
    private fun withCurrentLayout(tiles: List<TileData>): List<TileData> {
        val position = config.tiles.withIndex().associate { (index, tile) -> tile.id to index }
        val current = config.tiles.associateBy { it.id }
        return tiles.map { data ->
            val tile = current[data.tile.id] ?: return@map data
            data.copy(tile = data.tile.copy(width = tile.width, height = tile.height, color = tile.color))
        }.sortedBy { position[it.tile.id] ?: Int.MAX_VALUE }
    }

    /**
     * Every pinnable type for the add picker, each marked whether it is on the dashboard
     * already: then it is offered again, as a further tile for a different window or face.
     */
    /** Whether the insights tile is on the dashboard; there is only ever one. */
    val hasInsightsTile: Boolean get() = config.has(Tile.INSIGHTS)

    /** Whether the cycle tile is on the dashboard; there is only ever one. */
    val hasCycleTile: Boolean get() = config.has(Tile.CYCLE)

    /** Whether the active-minutes tile is on the dashboard; there is only ever one. */
    val hasActiveTile: Boolean get() = config.has(Tile.ACTIVE)

    /** Whether the overview tile is on the dashboard; there is only ever one. */
    val hasOverviewTile: Boolean get() = config.has(Tile.OVERVIEW)

    private val _cycleRecorded = MutableStateFlow(false)

    /** Whether a period was recorded in the last year, so the add picker offers the cycle tile. */
    val cycleRecorded: StateFlow<Boolean> = _cycleRecorded.asStateFlow()

    /** Looks whether to offer the cycle tile; the picker asks when it opens. */
    fun checkCycleRecorded() {
        viewModelScope.launch {
            _cycleRecorded.value = catching {
                val granted = repository.grantedPermissions()
                val today = LocalDate.now()
                readCycleDays(granted, today)?.values?.any { it.bleeding } == true
            }.getOrDefault(false)
        }
    }

    /**
     * Bleeding days for the year up to [date], merged across writers, or null without access.
     * Periods and flow share one permission and are all a cycle needs: the other layers mark
     * a day, they never start one.
     */
    private suspend fun readCycleDays(granted: Set<String>, date: LocalDate): Map<LocalDate, CycleDay>? {
        val permission = RecordRegistry.spec(MenstruationPeriodRecord::class).permission
        if (permission !in granted) return null
        val zone = HealthRepository.DEFAULT_ZONE
        // A period running into the window from before it would give a false day 1.
        val from = date.minusDays(CYCLE_TILE_DAYS + CYCLE_MARGIN_DAYS).atStartOfDay(zone).toInstant()
        val to = date.plusDays(1).atStartOfDay(zone).toInstant()
        val range = TimeRangeFilter.between(from, to)
        val records = CycleRecords(
            periods = repository.read(MenstruationPeriodRecord::class, range),
            flows = repository.read(MenstruationFlowRecord::class, range),
        )
        return mergeCycleDays(records, zone)
    }

    fun addableTypes(): List<AddCandidate> = RecordRegistry.all
        .filter { it.isPinnable }
        .sortedBy { it.type.simpleName }
        .map { AddCandidate(it, pinned = config.has(it.type.simpleName.orEmpty())) }

    fun showPreviousDay() = showDate(_state.value.date.minusDays(1))

    fun showNextDay() {
        if (!_state.value.canStepForward) return
        showDate(_state.value.date.plusDays(1))
    }

    /**
     * Opens any day up to today; a later one is today. The day is the app's (see [SharedDate]),
     * so a detail screen opened next ends its windows on it, and a day picked there comes back
     * here through the same call.
     */
    fun showDate(date: LocalDate) {
        SharedDate.set(date)
        val shown = SharedDate.current
        if (shown == _state.value.date) return
        saved[KEY_DATE] = shown.toString()
        _state.update { it.copy(date = shown) }
        reload()
    }

    /**
     * Loads every tile for the selected day.
     *
     * Concurrency is capped for the same reason the catalog probe caps it: a full dashboard
     * would otherwise fire a tile's worth of IPC calls at Health Connect simultaneously.
     */
    private suspend fun loadTiles() {
        val shared = base.sharing()
        repository = shared
        try {
            loadTilesSharing()
        } finally {
            // Counts only: how much one load asks twice is worth measuring from adb.
            shared.sharedReads?.let { Log.i(TAG, "reads: ${it.issued} sent, ${it.shared} shared, ${it.calls} calls, ${HealthRepository.callsSent.get()} since start") }
            if (CallTally.ACTIVE) Log.i(TAG, "callers: ${CallTally.drain()}")
            // Unless a newer load has taken over: its reads must stay shared.
            if (repository === shared) repository = base
        }
    }

    private suspend fun loadTilesSharing() {
        val date = _state.value.date
        val sameDay = tilesDate == date
        val insightsTile = config.tiles.firstOrNull { it.isInsights }
        val cycleTile = config.tiles.firstOrNull { it.isCycle }
        val activeTile = config.tiles.firstOrNull { it.isActive }
        val overviewTile = config.tiles.firstOrNull { it.isOverview }
        _state.update { state ->
            state.copy(
                layout = config.tiles.map(Tile::id),
                cycle = cycleTile?.let { tile ->
                    state.cycle?.takeIf { sameDay }?.copy(tile = tile) ?: CycleTileData(tile)
                },
                active = activeTile?.let { tile ->
                    ActiveTileData(tile, state.active?.read?.takeIf { sameDay }, locked = !AppEntitlements.current.pro.value.allows(Feature.ACTIVE_MINUTES))
                },
                insights = insightsTile?.let { tile ->
                    InsightsTileData(tile, state.insights?.insights?.takeIf { sameDay }, locked = !AppEntitlements.current.pro.value.allows(Feature.INSIGHTS))
                },
                // The rows only for the same day and the same types: another day's figures must
                // not stand under the new date, nor last choice's under this one's.
                overview = overviewTile?.let { tile ->
                    OverviewTileData(
                        tile,
                        state.overview?.takeIf { sameDay && it.tile.overviewPicks == tile.overviewPicks }?.rows,
                        locked = !AppEntitlements.current.pro.value.allows(Feature.OVERVIEW),
                    )
                },
            )
        }
        // Always re-read: permissions are authoritative from Health Connect and can be
        // revoked while backgrounded, so they are never taken from the cache.
        val granted = try {
            repository.grantedPermissions()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not "nothing granted": every tile would show the lock and ask for access already
            // given. Each tile says it could not load, and the next resume tries again.
            _state.update { state ->
                state.copy(
                    tiles = config.tiles.mapNotNull { tile ->
                        tile.spec?.let { TileData(tile = tile, spec = it, loading = false, failed = true) }
                    },
                    loading = false,
                )
            }
            return
        }

        val now = System.currentTimeMillis()
        // Colour left out: it changes nothing read, and a new colour must not cost a reload.
        val key = CacheKey(date, config.tiles.map { it.copy(color = TileColor.DEFAULT) }, sources, preferred, granted, now)
        val loadedTiles = _state.value.tiles.takeIf { tiles -> tiles.none { it.loading || it.failed } }
        if (loadedTiles != null && cache?.isFresh(now, key) == true) {
            // Nothing the values depend on has changed and they are still fresh, so the reads
            // would return what is already on screen. Skipping them is what keeps the
            // dashboard from blanking on the way back from a tile.
            return
        }

        // "Fewer requests", past the hold: ask Health Connect what was written since the last
        // load and read only that. A full load of 37 tiles was about 220 calls on the owner's
        // phone even with past days kept (01.12.2026); most tiles had not changed. Null where
        // everything is read: no token yet, a deletion (which names no type), an expired token.
        val changes = changeToken
            ?.takeIf { ReadPolicy.fewerReads && loadedTiles != null && cache?.sameInputs(key) == true }
            ?.let { token -> catching { repository.changedSince(token) }.getOrNull() }
        val changed: Set<String>? = changes?.types?.mapTo(mutableSetOf()) { it.simpleName.orEmpty() }
        // The token for the load after this one, taken before reading so nothing written
        // meanwhile is missed: at worst it is read twice.
        val nextToken = if (ReadPolicy.fewerReads) {
            changes?.next ?: catching { repository.changesToken(watchedTypes(granted)) }.getOrNull()
        } else {
            null
        }
        /** Whether a type's figures still stand: nothing written for it, and not one that grows with time. */
        fun stands(typeName: String) = changed != null && typeName !in changed && typeName !in GROWS_WITHOUT_RECORDS
        if (changed != null) Log.i(TAG, "changed since last load: ${changed.size} types")

        val previous = if (sameDay) _state.value.tiles.associateBy { it.tile.id } else emptyMap()
        val placeholders = config.tiles.mapNotNull { tile ->
            tile.spec?.let { placeholderOf(tile, it, granted) }
        }

        // Only the first load of a day has nothing to show. Afterwards the previous values stay
        // on screen while the re-read runs: replacing them with empty placeholders is what made
        // the dashboard blank and refill on the way back from a tile, and the cache above
        // only hides that for as long as its TTL lasts. A stale number for a moment is a
        // better answer than no number, since it is what the tile showed a second ago.
        val shown = placeholders.map { placeholder ->
            val carried = previous[placeholder.tile.id] ?: return@map placeholder
            // Source included: a value read under one filter must not be shown against
            // another, or changing the preferred app leaves the old app's number on screen
            // under the new app's name until the read returns.
            if (carried.loading ||
                carried.failed ||
                carried.granted != placeholder.granted ||
                carried.requestedSource != placeholder.requestedSource
            ) {
                placeholder
            } else {
                placeholder.copy(
                    source = carried.source,
                    companionCurves = carried.companionCurves,
                    value = carried.value,
                    secondaryValue = carried.secondaryValue,
                    valueDate = carried.valueDate,
                    curve = carried.curve,
                    sessions = carried.sessions,
                    trend = carried.trend,
                    streak = carried.streak.takeIf { carried.tile.goalKey == placeholder.tile.goalKey } ?: 0,
                    adaptiveGoal = carried.adaptiveGoal.takeIf { carried.tile.goalKey == placeholder.tile.goalKey },
                    shownSpan = carried.shownSpan,
                    standing = carried.standing,
                    chart = carried.chart,
                    bodyReadings = carried.bodyReadings,
                    bodyCurves = carried.bodyCurves,
                    bodyWindow = carried.bodyWindow,
                    heatmap = carried.heatmap,
                    heatmapCapped = carried.heatmapCapped,
                    loading = false,
                )
            }
        }
        _state.update { it.copy(tiles = shown, loading = false) }
        tilesDate = date

        // Keep the previous arrows and streaks until the new ones arrive, as with the values
        // above -- the streak only while the goal is the same, since a new goal is a new count.
        fun withCarried(tile: TileData): TileData {
            val carried = previous[tile.tile.id]
            return if (carried != null && carried.source == tile.source) {
                tile.copy(
                    trend = carried.trend,
                    streak = carried.streak.takeIf { carried.tile.goalKey == tile.tile.goalKey } ?: 0,
                    adaptiveGoal = carried.adaptiveGoal.takeIf { carried.tile.goalKey == tile.tile.goalKey },
                )
            } else {
                tile
            }
        }

        val started = System.currentTimeMillis()
        val gate = Semaphore(MAX_CONCURRENT_TILES)
        val read = coroutineScope {
            // The overview with the tiles, not after them: it heads the owner's dashboard, and
            // waiting for every tile and arrow left it a spinner for 15-21 s (10.11.2026). Its own
            // gate, not the tiles': sharing theirs, the weeks read after each figure queued behind
            // all 37 tiles and came 15 s late, breathing's month later still (11.11.2026). A type
            // that also has a tile of its own is still read once, since the reads are shared.
            launch(CallTally.Part("overview")) { loadOverview(granted, date, Semaphore(OVERVIEW_CONCURRENT_READS), started, ::stands) }
            val loaded = coroutineScope {
                placeholders.mapIndexed { index, placeholder ->
                    async {
                        val standing = previous[placeholder.tile.id]?.takeIf { stands(placeholder.tile.typeName) }
                        if (standing != null) {
                            standing
                        } else if (!placeholder.granted) {
                            placeholder.copy(loading = false)
                        } else {
                            gate.withPermit {
                                val tileStarted = System.currentTimeMillis()
                                withContext(CallTally.Part("tile ${placeholder.tile.typeName}")) {
                                    load(placeholder, date, RecordRegistry.HISTORY_PERMISSION in granted)
                                }.also {
                                    val now = System.currentTimeMillis()
                                    // Times only: which tile waited and which one read slowly.
                                    Log.i(TAG, "tile $index ${placeholder.tile.typeName} waited ${tileStarted - started} took ${now - tileStarted} done ${now - started} ms failed=${it.failed}")
                                }
                            }
                        }.also { tile ->
                            // Each tile as soon as it is read: waiting for all of them kept the
                            // first ones, ready after 1-4 s, behind a stalled read for 29 s on the
                            // owner's phone (07.11.2026), and a cold start showed nothing but
                            // "loading" meanwhile. A cancelled load publishes nothing; see below.
                            currentCoroutineContext().ensureActive()
                            val shownTile = withCarried(tile)
                            _state.update { state ->
                                if (state.date != date) {
                                    state
                                } else {
                                    state.copy(
                                        tiles = state.tiles.map { current ->
                                            if (current.tile.id == shownTile.tile.id) {
                                                shownTile.copy(tile = current.tile)
                                            } else {
                                                current
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
            // A cancelled load must stop here. Its reads swallow the cancellation and come back
            // empty, so publishing them put a dash in every tile -- on each cold start, where
            // ON_RESUME cancels the load `init` began -- and the cache below kept those dashes
            // on screen when returning from a tile.
            currentCoroutineContext().ensureActive()
            _state.update { it.copy(tiles = withCurrentLayout(loaded.map(::withCarried))) }
            // Timing and count only, never a value: how long the dashboard takes to fill is the
            // cost every per-tile read adds to, so it is worth being able to measure from adb.
            Log.i(TAG, "loaded ${loaded.size} tiles in ${System.currentTimeMillis() - started} ms")

            val kept = placeholders.filter { previous[it.tile.id] != null && stands(it.tile.typeName) }.map { it.tile.id }.toSet()
            val trended = withCurrentLayout(loadTrends(loaded, date, gate, kept))
            currentCoroutineContext().ensureActive()
            // Only if nothing has replaced these tiles in the meantime -- a day step or a source
            // change starts a new load, and its tiles must not receive this load's arrows.
            _state.update { state ->
                if (state.date == date && state.tiles.map { it.tile } == trended.map { it.tile }) {
                    state.copy(tiles = trended)
                } else {
                    state
                }
            }
            Log.i(TAG, "trends in ${System.currentTimeMillis() - started} ms")

            // The cycle on the day shown: two reads of a few records a month, after the numbers.
            val cycle = _state.value.cycle
            if (cycle != null) {
                val read = catching { readCycleDays(granted, date) }
                currentCoroutineContext().ensureActive()
                val shown = read.fold(
                    onSuccess = { days ->
                        if (days == null) cycle.copy(now = null, loaded = true, noAccess = true, failed = false)
                        else cycle.copy(now = cycleNow(days, date), loaded = true, noAccess = false, failed = false)
                    },
                    onFailure = { cycle.copy(now = null, loaded = true, failed = true) },
                )
                _state.update { state ->
                    state.cycle?.takeIf { it.tile.id == cycle.tile.id }?.let { state.copy(cycle = shown.copy(tile = it.tile)) } ?: state
                }
            }

            // After the numbers and their arrows, so the tile never holds up a figure. Always this
            // week, whatever day the dashboard shows -- the tile says "this week".
            val insights = _state.value.insights
                ?.takeUnless { shown -> changed != null && shown.insights != null && insightTypes(granted).none { it.type.simpleName in changed } }
            if (insights != null && !insights.locked) {
                val read = withContext(CallTally.Part("insights")) {
                    readInsights(repository, sourceStore, insightTypes(granted), LocalDate.now(), gate)
                }
                currentCoroutineContext().ensureActive()
                _state.update { state ->
                    state.insights?.takeIf { it.tile.id == insights.tile.id }
                        ?.let { state.copy(insights = it.copy(insights = read)) } ?: state
                }
                Log.i(TAG, "insights (${read.size} types) in ${System.currentTimeMillis() - started} ms")
            }

            // Last: the seven days up to the day shown, four reads, one of them a week of heart rate.
            // Without a maximum set in the settings it first looks one up from a year of monthly
            // maxima, about 5 s on a cold start on the owner's phone (07.11.2026) -- the insights
            // tile above, about 1.5 s, waited behind it while this came before it.
            val active = _state.value.active
                ?.takeUnless { shown -> changed != null && shown.read != null && ACTIVE_TYPES.none { it in changed } }
            if (active != null && !active.locked) {
                val read = withContext(CallTally.Part("active")) {
                    readActive(repository, sourceStore, settingsStore, granted, date.minusDays(ACTIVE_DAYS - 1L), date)
                }
                currentCoroutineContext().ensureActive()
                _state.update { state ->
                    state.active?.takeIf { it.tile.id == active.tile.id }?.let { state.copy(active = it.copy(read = read)) } ?: state
                }
            }
            loaded
        }
        // A failed tile is not an answer worth keeping: the next resume must read it again. Only
        // once the overview is in too: a load cancelled while it read left a figure spinning,
        // and the next resume, finding this, read nothing (11.11.2026).
        if (read.none(TileData::failed)) {
            cache = key.copy(loadedAt = System.currentTimeMillis())
            changeToken = nextToken
        }
    }

    /** Every granted type, so one token answers for tiles, overview, insights and active minutes alike. */
    private fun watchedTypes(granted: Set<String>): Set<KClass<out Record>> =
        RecordRegistry.all.filter { it.permission in granted }.map { it.type }.toSet()

    /**
     * A tile of [spec] before it is read: whether it may be, and the app it asks for. The
     * preference is provisional here: [load] drops it for a type the preferred app never
     * wrote, and reports back what it actually used.
     */
    private fun placeholderOf(tile: Tile, spec: RecordTypeSpec<*>, granted: Set<String>): TileData {
        val requested = when (val chosen = sources[tile.typeName]) {
            SourceStore.ALL_SOURCES -> null
            null -> preferred
            else -> chosen
        }
        return TileData(
            tile = tile,
            spec = spec,
            granted = spec.permission in granted,
            source = requested,
            requestedSource = requested,
        )
    }

    /**
     * The overview's rows, in the order chosen: each type's day as its own single cell reads it,
     * through [loadDay], with the day set against the 30 days before. A type no longer known is
     * left out; one not granted keeps its row, to say so. Each row is shown as it is read, as
     * the tiles are, so a slow one -- breathing pages through a month of readings -- holds up
     * only its own figure. Same-day rows already on screen stay until their new ones arrive.
     */
    private suspend fun loadOverview(
        granted: Set<String>,
        date: LocalDate,
        gate: Semaphore,
        started: Long,
        stands: (String) -> Boolean = { false },
    ) {
        val overview = _state.value.overview?.takeIf { !it.locked } ?: return
        // Each type's goal as its own tile keeps it -- a goal is the person's, the same on every
        // tile of a type -- or the type's default where it has no tile.
        val picks = overview.tile.overviewPicks.mapNotNull { name ->
            val own = config.tiles.firstOrNull { it.typeName == name }
            val tile = own?.let { Tile(name, goal = it.goal, adaptiveGoal = it.adaptiveGoal, goalFloor = it.goalFloor) } ?: Tile(name)
            RecordRegistry.specOrNull(name)?.let { placeholderOf(tile, it, granted) }
        }
        fun publish(change: (List<OverviewRow>) -> List<OverviewRow>) = _state.update { state ->
            val current = state.overview?.takeIf { it.tile.id == overview.tile.id && it.tile.overviewPicks == overview.tile.overviewPicks }
            if (current == null || state.date != date) state else state.copy(overview = current.copy(rows = change(current.rows.orEmpty())))
        }
        publish { shown ->
            shown.takeIf { it.size == picks.size } ?: picks.map { OverviewRow(it.copy(loading = it.granted)) }
        }
        coroutineScope {
            picks.forEachIndexed { index, placeholder ->
                launch {
                    suspend fun show(read: suspend () -> OverviewRow): OverviewRow {
                        val row = gate.withPermit {
                            val rowStarted = System.currentTimeMillis()
                            read().also {
                                val now = System.currentTimeMillis()
                                // Times only, as for the tiles: which figure waited, which read slowly.
                                Log.i(TAG, "overview $index ${placeholder.spec.type.simpleName} waited ${rowStarted - started} took ${now - rowStarted} done ${now - started} ms")
                            }
                        }
                        // A cancelled read comes back empty, and must not replace a figure.
                        currentCoroutineContext().ensureActive()
                        publish { rows -> rows.mapIndexed { at, shown -> if (at == index) row else shown } }
                        return row
                    }
                    val spec = placeholder.spec
                    // A row whose type has nothing new keeps its figure, as a tile does.
                    val shownRow = _state.value.overview?.rows?.getOrNull(index)
                    if (stands(spec.type.simpleName.orEmpty()) && shownRow != null && !shownRow.data.loading && !shownRow.data.failed) return@launch
                    when {
                        !placeholder.granted -> publish { rows ->
                            rows.mapIndexed { at, shown -> if (at == index) OverviewRow(placeholder.copy(loading = false)) else shown }
                        }
                        // The day's mean first, then the month for its usual range: on the owner's
                        // phone the month of breathing took 15 s while every other figure was in
                        // after 2 (11.11.2026). A month that fails keeps the day's figure.
                        spec.tile.dailyMeans && spec.aggregate == null -> {
                            var day: OverviewRow? = null
                            show { dailyMeanRow(placeholder, date, withUsual = false).also { day = it } }
                            show {
                                val month = dailyMeanRow(placeholder, date, withUsual = true)
                                month.takeUnless { it.data.failed } ?: requireNotNull(day)
                            }
                        }
                        // The figure first, then its week and its goal: reads that need not hold
                        // the figure up. The week for any size -- the 2x2 tile draws it, and the
                        // overview's own screen at every size. The goal, where it adapts, as the
                        // type's ring reads it from a year of days: ahead of the figure it kept
                        // steps waiting 10 s on the owner's phone (11.11.2026).
                        else -> {
                            val row = show { overviewRow(placeholder, date) }
                            val week = readsHeatmap(spec) && !row.data.failed
                            if (week || row.data.tile.goalRule != null) {
                                show {
                                    val goal = adaptiveGoalOf(row.data, date)
                                    row.copy(
                                        data = goal?.let { row.data.copy(adaptiveGoal = it) } ?: row.data,
                                        week = if (week) weekOf(row, date) else null,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Log.i(TAG, "overview (${picks.size} types) in ${System.currentTimeMillis() - started} ms")
    }

    private suspend fun overviewRow(placeholder: TileData, date: LocalDate): OverviewRow {
        val spec = placeholder.spec
        // The single cell's own path, so the figure is the one the type's tile shows. Its curve
        // is dropped: the overview draws none.
        val day = loadDay(placeholder, date).copy(curve = emptyList())
        val value = day.value
        val metric = spec.aggregate
        // A running total part-way through today is below its usual day by nature, a carried
        // reading is another day's, and a week's HRV is judged by its own standing.
        val judged = value != null &&
            metric != null &&
            day.valueDate == null &&
            spec.tile.form != TileSpec.Form.SESSIONS &&
            !spec.tile.nightlyStatus &&
            !(spec.tile.cumulativeIntraday && date == LocalDate.now())
        if (!judged) return OverviewRow(day)
        val origins = day.source?.let { setOf(DataOrigin(it)) } ?: emptySet()
        // The arrow's own read of the 30 days, shared with it where the type has a tile.
        val before = catching { repository.trendBefore(requireNotNull(metric), date, origins) }.getOrNull()
        return OverviewRow(day, before?.copy(recent = requireNotNull(value)))
    }

    /**
     * The week behind [row]'s figure, as the type's calendar reads its days: each night by the
     * morning it ended on, workouts summed by the day, any other type from its daily aggregate.
     * The day shown is the figure itself where it is that day's own, so the last bar is the
     * number above it: today's total ends at now there, and the calendar's would not. Read from
     * a day early, so the first morning's night, begun the evening before, is whole.
     */
    private suspend fun weekOf(row: OverviewRow, date: LocalDate): List<Double?>? {
        val data = row.data
        val origins = data.source?.let { setOf(DataOrigin(it)) } ?: emptySet()
        val days = repository.readHeatmap(data.spec, date.minusDays(WEEK_DAYS.toLong()), date, origins)?.values ?: return null
        val own = data.value.takeIf { data.valueDate == null && data.spec.tile.form != TileSpec.Form.SESSIONS }
        return List(WEEK_DAYS) { at ->
            val day = date.minusDays((WEEK_DAYS - 1 - at).toLong())
            if (day == date && own != null) own else days[day]
        }
    }

    /**
     * A type with readings and no aggregate -- breathing: the day's mean of its readings, one
     * writer a day as its chart takes them, against the 30 days before from the same read.
     * The latest reading, which its own tile shows, said little about a night of them. Without
     * [withUsual], the day alone: the figure, quickly, before the month behind its strip.
     */
    private suspend fun dailyMeanRow(placeholder: TileData, date: LocalDate, withUsual: Boolean): OverviewRow {
        val spec = placeholder.spec
        val zone = HealthRepository.DEFAULT_ZONE
        val first = if (withUsual) date.minusDays(TREND_DAYS.toLong()) else date
        val source = resolveSource(placeholder, dayInstants(date))
        val origins = source?.let { setOf(DataOrigin(it)) } ?: emptySet()
        val daily = DailyReadings(zone, first)
        val reads = Reads()
        reads.attempt {
            repository.forEachPage(
                spec.type,
                TimeRangeFilter.between(first.atStartOfDay(zone).toInstant(), date.plusDays(1).atStartOfDay(zone).toInstant()),
                origins,
            ) { page ->
                page.forEach { record ->
                    val origin = record.metadata.dataOrigin.packageName
                    spec.pointsOf(record).forEach { daily.add(it.time, it.value, origin) }
                }
            }
        }
        val means = daily.dailyMeans()
        val value = means[date]
        val usual = value?.takeIf { withUsual }?.let { mean -> trendOf(List(TREND_DAYS) { means[first.plusDays(it.toLong())] })?.copy(recent = mean) }
        return OverviewRow(
            placeholder.copy(source = source, value = value, loading = false, failed = value == null && reads.failed),
            usual,
            dayMean = true,
            // The week from the same month's means, at no further read.
            week = if (withUsual) List(WEEK_DAYS) { means[date.minusDays((WEEK_DAYS - 1 - it).toLong())] } else null,
        )
    }

    /**
     * A tile's number always comes from aggregation, never from summing records: a day total
     * is exactly where several apps writing the same metric would double-count.
     *
     * Types with no aggregate metric cannot show a total at all. They fall back to the latest
     * reading of the day, which is a different statement -- a weight, not a sum -- and is the
     * only honest number available for them.
     */
    private suspend fun load(placeholder: TileData, date: LocalDate, historyGranted: Boolean): TileData {
        val data = loadTile(placeholder, date, historyGranted)
        return adaptiveGoalOf(data, date)?.let { data.copy(adaptiveGoal = it) } ?: data
    }

    /**
     * The day's adaptive goal, read with the tile's value rather than with its streak after
     * every tile is in: a steps ring waited for the whole dashboard while a steps chart beside
     * it drew the same goal at once (12.10.2026). The year it replays is the one the chart's
     * goal line and the streak read too, so shared reads read it once for all three.
     */
    private suspend fun adaptiveGoalOf(data: TileData, date: LocalDate): Double? {
        val rule = data.tile.goalRule ?: return null
        if (!data.granted || data.spec.tile.form != TileSpec.Form.RING || data.shownSpan != Span.DAY) return null
        val metric = data.spec.aggregate ?: return null
        val fixed = data.tile.effectiveGoal?.let(data.spec::display)?.takeIf { it > 0.0 } ?: return null
        val origins = data.source?.let { setOf(DataOrigin(it)) } ?: emptySet()
        return try {
            resolveGoal(fixed, rule, date, repository.dailyTotalsOf(metric, origins)).goal(date)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The trends pass tries again; until then the tile shows its number without a ring.
            null
        }
    }

    private suspend fun loadTile(placeholder: TileData, date: LocalDate, historyGranted: Boolean): TileData {
        val tile = placeholder.tile
        if (showsBody(tile)) {
            val day = loadDay(placeholder, date)
            val weighed = day.valueDate ?: date
            val readings = bodyReadings(date).map { if (it.date == weighed) it.copy(date = null) else it }
            // Curves only where there is room for them and a window to draw: a 2x2 tile over
            // more than a day. A 2x1 row is too short for a curve beside its name and number.
            if (tile.height < 2 || tile.span == Span.DAY) return day.copy(bodyReadings = readings)
            val start = windowStart(tile.span, 0, date)
            val end = windowEnd(tile.span, 0, date)
            val curves = (listOf(WEIGHT_TYPE) + BODY_PARTS).mapNotNull { typeName ->
                val spec = RecordRegistry.specOrNull(typeName) ?: return@mapNotNull null
                try {
                    typeName to dailyMeans(repository.recordsIn(spec, start, end).flatMap { spec.pointsOf(it) })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }.toMap()
            return day.copy(bodyReadings = readings, bodyCurves = curves, bodyWindow = start..end, shownSpan = tile.span)
        }
        if (showsCalendar(tile)) return loadCalendar(placeholder, date, historyGranted)
        if (!showsWindow(tile)) return loadDay(placeholder, date)

        // The day's own path still supplies a day's number -- a carried weight, a ring, the
        // floor under a running tally -- and the chart comes from the detail screen's loader,
        // so the tile draws exactly the chart its tap opens.
        val day = if (tile.span == Span.DAY) loadDay(placeholder, date) else null
        // The window ends on the day shown, as the detail screen's does: a year is the 365
        // days back from it.
        val source = day?.source ?: resolveSource(
            placeholder,
            TimeRangeFilter.between(windowStart(tile.span, 0, date), windowEnd(tile.span, 0, date)),
        )
        val capped = tile.span.needsHistoryPermission(0, date) && !historyGranted
        val reads = Reads()
        val chart = reads.attempt {
            TileChartLoader(repository, store, today = date).chart(placeholder.spec, tile.span, 0, capped, source, withStreak = false, tile = tile)
        }

        // The chosen readings over the day's sessions: its night -- the longest sleep, not a
        // nap after it -- read over the night itself, which begins the evening before the day
        // it is credited to; the last workout, or the last two where a taller tile has room.
        val kind = placeholder.spec.tile.sessionKind
        val companionCurves = tile.companion
            ?.takeIf { it in companionsOf(tile.typeName) && tile.span == Span.DAY && kind != null }
            ?.let { type ->
                val sessions = chart?.sessions.orEmpty()
                val picked = if (kind == Session.Kind.SLEEP) {
                    listOfNotNull(sessions.night())
                } else {
                    sessions.filter { it.kind == kind }.takeLast(if (tile.height == 1) 1 else MAX_COMPANION_SESSIONS)
                }
                picked.mapNotNull { session ->
                    reads.attempt { repository.readingsDuring(session, type) }?.let { session to it }
                }
            }
            .orEmpty()

        return (day ?: placeholder.copy(source = source)).copy(
            companionCurves = companionCurves,
            value = day?.value ?: chart?.total,
            secondaryValue = day?.secondaryValue ?: chart?.secondaryTotal,
            sessions = day?.sessions ?: chart?.sessions.orEmpty(),
            standing = day?.standing ?: chart?.hrv?.day?.standing,
            shownSpan = tile.span,
            chart = chart,
            loading = false,
            failed = chart == null && (reads.failed || day?.failed == true),
        )
    }

    /**
     * Whether [tile] is drawn with its own window or face, rather than as the day's value.
     *
     * Large tiles only, and so Pro only: without it every tile is drawn as one cell, and a
     * single cell has room for neither a chart nor a label saying which window it covers.
     */
    private fun showsWindow(tile: Tile): Boolean =
        AppEntitlements.current.pro.value.allows(Feature.TILE_SIZES) &&
            tile.isLarge &&
            tile.face != TileFace.BODY && tile.face != TileFace.CALENDAR &&
            (tile.span != Span.DAY || tile.face != TileFace.VALUE)

    /**
     * The calendar face's year: the last 365 days, as the detail screen's year, or the
     * calendar year with the days to come left blank -- never read, since nothing is there.
     */
    private suspend fun loadCalendar(placeholder: TileData, date: LocalDate, historyGranted: Boolean): TileData {
        val tile = placeholder.tile
        val (first, last) = if (tile.calendarYear) {
            date.withDayOfYear(1) to date.withDayOfYear(1).plusYears(1).minusDays(1)
        } else {
            Span.YEAR.startDate(0, date) to date
        }
        val source = resolveSource(
            placeholder,
            TimeRangeFilter.between(first.atStartOfDay(), minOf(last, date).plusDays(1).atStartOfDay()),
        )
        val heatmap = repository.readHeatmap(
            placeholder.spec,
            first,
            last,
            source?.let { setOf(DataOrigin(it)) } ?: emptySet(),
            through = minOf(date, LocalDate.now()),
        )
        val headline = heatmap?.let { calendarHeadline(placeholder.spec, it) }
        return placeholder.copy(
            source = source,
            heatmap = heatmap,
            value = headline?.first,
            secondaryValue = headline?.second,
            heatmapCapped = !historyGranted && first.isBefore(LocalDate.now().minusDays(HISTORY_FREE_DAYS)),
            shownSpan = Span.YEAR,
            loading = false,
        )
    }

    /** Whether [tile] is a large tile showing the calendar face: Pro for the size and for the calendar. */
    private fun showsCalendar(tile: Tile): Boolean {
        val pro = AppEntitlements.current.pro.value
        return pro.allows(Feature.TILE_SIZES) && pro.allows(Feature.YEAR_HEATMAP) &&
            tile.isLarge && tile.face == TileFace.CALENDAR && tile.spec?.let(::readsHeatmap) == true
    }

    /** Whether [tile] is a large weight tile showing the body face; Pro only, like any face. */
    private fun showsBody(tile: Tile): Boolean =
        AppEntitlements.current.pro.value.allows(Feature.TILE_SIZES) &&
            tile.isLarge &&
            tile.face == TileFace.BODY &&
            tile.typeName == WEIGHT_TYPE

    /**
     * The body face's parts: each type's latest reading up to and including [date], from all
     * writers. A type not granted or never measured is left out, so the tile lists what is
     * known rather than a row of dashes.
     */
    private suspend fun bodyReadings(date: LocalDate): List<BodyReading> =
        BODY_PARTS.mapNotNull { typeName ->
            val spec = RecordRegistry.specOrNull(typeName) ?: return@mapNotNull null
            try {
                lastReadingBefore(spec, date.plusDays(1), emptySet())?.let { (day, value) -> BodyReading(spec, value, day) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }

    /**
     * The per-type choice, else the preferred app where it wrote into [range].
     *
     * A per-type choice stands even when it comes up empty -- it was made deliberately for
     * this type. A global preference is only a default, so a type the preferred app never
     * writes falls back to all sources rather than showing an empty tile, which would read as
     * missing data instead of as a filter matching nothing.
     */
    private suspend fun resolveSource(placeholder: TileData, range: TimeRangeFilter): String? {
        val spec = placeholder.spec
        sources[spec.type.simpleName]?.let { chosen ->
            return chosen.takeUnless { it == SourceStore.ALL_SOURCES }
        }
        return placeholder.source?.takeIf { pkg ->
            catching {
                repository.read(spec.type, range, maxRecords = LATEST_ONLY, origins = setOf(DataOrigin(pkg)))
                    .isNotEmpty()
            }.getOrDefault(false)
        }
    }

    /** The tile for the dashboard's day, as every single cell shows it. */
    private suspend fun loadDay(placeholder: TileData, date: LocalDate): TileData {
        val spec = placeholder.spec

        // A session tile counts spans rather than measuring a metric, so neither branch below
        // describes it: its face is how many activities there were, not how much of anything.
        val reads = Reads()
        spec.tile.sessionKind?.takeIf { spec.tile.form == TileSpec.Form.SESSIONS }?.let { kind ->
            val sessions = reads.attempt { daySessions(date, kind) }
            return placeholder.copy(sessions = sessions.orEmpty(), loading = false, failed = sessions == null)
        }

        val metric = spec.aggregate

        val effective = resolveSource(placeholder, dayInstants(date))
        val tile = placeholder.copy(source = effective)
        val origins = effective?.let { setOf(DataOrigin(it)) } ?: emptySet()

        // HRV's tile number is the week's mean of nightly values, coloured against the usual
        // range -- the latest five-minute reading said nothing about how the week went.
        if (spec.tile.nightlyStatus) {
            val window = reads.attempt { repository.hrvWindow(date, date, origins) }
            val day = window?.days?.singleOrNull()
            return tile.copy(value = day?.weekMean, standing = day?.standing, loading = false, failed = window == null)
        }

        val value = if (metric != null) {
            dayTotal(spec, metric, date, origins, tile.source, reads)
        } else {
            reads.attempt {
                repository.read(
                    spec.type,
                    dayInstants(date),
                    maxRecords = LATEST_ONLY,
                    origins = origins,
                )
                    .firstOrNull()
                    ?.let { spec.pointsOf(it).lastOrNull()?.value }
            }
        }

        // Only beside a first value from the same day: a diastolic without its systolic, or one
        // paired with a carried reading from another day, would be half of two readings.
        val secondaryValue = if (value != null) {
            spec.secondaryAggregate?.let { second ->
                catching { repository.total(second, dayTotalFilter(date), origins) }.getOrNull()
            }
        } else {
            null
        }

        val curve = if (spec.tile.form == TileSpec.Form.CURVE) {
            catching { recentPoints(spec, date, origins) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        // Only where the day itself has nothing: a reading on the shown day always wins over
        // an older one, however recent.
        val carried = if (value == null && spec.tile.carryLastReading) {
            reads.attempt { lastReadingBefore(spec, date, origins) }
        } else {
            null
        }

        // The active calories inside a day's total, read as their own tile would read them
        // from the same writers, so the ring's two colours come from one source.
        val stackedValue = if (value != null && spec.stackRemainder != null) {
            spec.stackComponents.singleOrNull()?.second?.let { partMetric ->
                RecordRegistry.all.firstOrNull { it.aggregate == partMetric }?.let { partSpec ->
                    catching { dayTotal(partSpec, partMetric, date, origins, tile.source, Reads()) }.getOrNull()
                }
            }
        } else {
            null
        }

        return tile.copy(
            value = value ?: carried?.second,
            secondaryValue = secondaryValue,
            stackedValue = stackedValue,
            valueDate = carried?.first,
            curve = curve,
            loading = false,
            // Only with nothing to show: a value that did arrive is the answer, whatever else
            // failed beside it.
            failed = value == null && carried == null && reads.failed,
        )
    }

    /** [spec]'s total for [date] as a tile shows it, from [origins]; [source] where one is chosen. */
    private suspend fun dayTotal(
        spec: RecordTypeSpec<*>,
        metric: AggregateMetric<*>,
        date: LocalDate,
        origins: Set<DataOrigin>,
        source: String?,
        reads: Reads,
    ): Double? {
        // One app's own records summed first, for a quantity that adds up: the aggregate
        // filtered to one writer still drops minutes another writer has priority for
        // (09.12.2026: 1,115 against the app's own 1,217). See TileChartLoader's ownTotal.
        // Also where one app wrote the whole day: its +00:00 stamps can move an hour into the
        // aggregate's day before (16.12.2026, 196 steps short). See TileChartLoader's ownTotal.
        val own = if (spec.tile.cumulativeIntraday) sumOwnRecords(spec, date, origins, chosen = source != null) else null
        val total = own ?: reads.attempt { repository.total(metric, dayTotalFilter(date), origins) }
            // Aggregation returns nothing for an interval as wide as its own bucket -- an
            // app posting one whole-day summary record. Summing that one app's records is
            // safe because a single writer cannot overlap itself; never for the combined
            // view, where resolving overlap is the whole point.
            ?: source?.let { sumOwnRecords(spec, date, origins, chosen = true) }
        // Today, a running tally labelled as the whole day is apportioned by the platform
        // and reads low; the writer's own figure is the floor. See openTally.
        return if (date == LocalDate.now()) {
            atLeast(total, catching { repository.openTally(spec, origins) }.getOrNull())
        } else {
            total
        }
    }

    /**
     * The newest reading before [date], with the day it was taken.
     *
     * A raw reading rather than an aggregate, which is safe for these types because each is a
     * measurement at a moment: two writers' weights are two readings, not an overlapping sum.
     * Looks back a year; past 30 days that needs the history permission, and without it the
     * platform quietly returns only what is newer, so an older weight simply is not found.
     */
    private suspend fun lastReadingBefore(
        spec: RecordTypeSpec<*>,
        date: LocalDate,
        origins: Set<DataOrigin>,
    ): Pair<LocalDate, Double>? {
        val zone = HealthRepository.DEFAULT_ZONE
        val latest = repository.read(
            spec.type,
            TimeRangeFilter.between(
                date.minusDays(CARRY_DAYS).atStartOfDay(zone).toInstant(),
                date.atStartOfDay(zone).toInstant(),
            ),
            maxRecords = LATEST_ONLY,
            origins = origins,
        ).firstOrNull() ?: return null
        val reading = spec.pointsOf(latest).lastOrNull() ?: return null
        return reading.time.atZone(zone).toLocalDate() to reading.value
    }

    /**
     * The trend arrows and goal streaks, fetched after the values are on screen.
     *
     * A month of daily buckets per tile nearly doubled the time to fill the dashboard when it
     * was read alongside each value -- measured on the phone, about 650 ms to 1200 ms for
     * eight tiles -- because the tiles are published together once the slowest finishes. The
     * arrow is secondary to the number, so the number no longer waits for it; the streak, which
     * may read back a year, even less so.
     */
    private suspend fun loadTrends(tiles: List<TileData>, date: LocalDate, gate: Semaphore, kept: Set<String> = emptySet()): List<TileData> =
        coroutineScope {
            tiles.map { data ->
                async(CallTally.Part("trend ${data.tile.typeName}")) {
                    // The arrow compares a day with the weeks before it, so it says nothing
                    // about a tile showing a week or a year; nor does a streak.
                    if (!data.granted || data.shownSpan != Span.DAY || data.tile.id in kept) return@async data
                    val origins = data.source?.let { setOf(DataOrigin(it)) } ?: emptySet()
                    val metric = data.spec.aggregate?.takeIf { data.spec.tile.form != TileSpec.Form.SESSIONS }
                    val trend = metric?.let {
                        gate.withPermit {
                            catching { repository.trendBefore(it, date, origins)?.direction }.getOrNull()
                        }
                    }
                    // A streak and an adaptive goal each read up to a year of daily totals: the
                    // reads "fewer requests" leaves out. The ring keeps its fixed goal.
                    val (streak, goal) = if (ReadPolicy.fewerReads) {
                        0 to null
                    } else {
                        gate.withPermit { catching { streakOf(data, date, origins) }.getOrNull() }
                            ?: (0 to data.adaptiveGoal)
                    }
                    data.copy(trend = trend, streak = streak, adaptiveGoal = goal)
                }
            }.awaitAll()
        }

    /**
     * The tile's current run: for a ring, of days its goal was met, against the value the
     * ring shows; for the activities tile, of days with an activity. Zero for every other tile.
     * Paired with the day's adaptive goal, where the ring's goal adapts: both come from the
     * same daily totals, each day of the run judged against its own goal.
     */
    private suspend fun streakOf(data: TileData, date: LocalDate, origins: Set<DataOrigin>): Pair<Int, Double?> {
        val tile = data.spec.tile
        val metric = data.spec.aggregate
        val goal = data.tile.effectiveGoal?.let(data.spec::display)?.takeIf { it > 0.0 }
        return when {
            tile.form == TileSpec.Form.RING && metric != null && goal != null -> {
                val resolved = resolveGoal(goal, data.tile.goalRule, date, repository.dailyTotalsOf(metric, origins))
                currentStreak(resolved.goal, date, data.value, resolved.daily) to
                    resolved.goal(date).takeIf { data.tile.goalRule != null }
            }
            tile.form == TileSpec.Form.SESSIONS && tile.sessionKind == Session.Kind.EXERCISE ->
                currentStreak(1.0, date, data.sessions.size.toDouble(), repository.dailyActivities()) to null
            else -> 0 to null
        }
    }

    /**
     * The day's sessions of one kind.
     *
     * Read unfiltered by source, matching the chart's bands: a session written by any app is
     * still a fact about what the user was doing, while the source filter is about which
     * app's *measurements* to trust. Overlapping duplicates are collapsed by [sessionsIn]
     * preferring the writer that named the activity, so a workout recorded by both a watch
     * and a machine counts once.
     */
    private suspend fun daySessions(date: LocalDate, kind: Session.Kind): List<Session> {
        val zone = HealthRepository.DEFAULT_ZONE
        val sessions = repository.sessionsIn(
            start = date.atStartOfDay(zone).toInstant(),
            end = date.plusDays(1).atStartOfDay(zone).toInstant(),
            kinds = setOf(kind),
        )
        // Workouts count their moving time, as on the screen the tile opens.
        return if (kind == Session.Kind.EXERCISE) repository.withMovement(sessions) else sessions
    }

    /** One app's own records for the day, combined. Only valid for a single-source filter. */
    private suspend fun sumOwnRecords(
        spec: RecordTypeSpec<*>,
        date: LocalDate,
        origins: Set<DataOrigin>,
        chosen: Boolean,
    ): Double? = catching {
        repository.read(spec.type, dayInstants(date), origins = origins)
            // Unchosen, only a day one app wrote alone: several overlap, and only the
            // aggregate resolves that.
            .takeIf { records -> chosen || records.map { it.metadata.dataOrigin.packageName }.distinct().size == 1 }
            ?.flatMap { spec.pointsOf(it) }
            ?.let { points -> spec.combine(points.map { it.value }) }
    }.getOrNull()

    /**
     * The trailing few hours of readings, for a curve tile.
     *
     * Raw points are safe here only because curve types are instantaneous -- a heart rate
     * sample is a reading at a moment, so overlapping writers duplicate points rather than
     * inflating a total. An interval type charted this way would double-count and would need
     * aggregation instead; TileSpec should not put one on a curve.
     *
     * On the current day the window ends now; on an earlier day it ends at that day's close,
     * so stepping back shows the same span rather than an empty slice.
     */
    private suspend fun recentPoints(
        spec: RecordTypeSpec<*>,
        date: LocalDate,
        origins: Set<DataOrigin>,
    ): List<Point> {
        val zone = HealthRepository.DEFAULT_ZONE
        val today = LocalDate.now()
        val end = if (date == today) Instant.now() else date.plusDays(1).atStartOfDay(zone).toInstant()
        val start = end.minus(CURVE_HOURS, ChronoUnit.HOURS)
            .coerceAtLeast(date.atStartOfDay(zone).toInstant())

        return repository.read(spec.type, TimeRangeFilter.between(start, end), origins = origins)
            .flatMap { spec.pointsOf(it) }
            .sortedBy { it.time }
    }

    private companion object {
        /** Read before the year, so a period running into it is not taken for a day 1. */
        const val CYCLE_MARGIN_DAYS = 60L

        const val TAG = "Dashboard"
        const val KEY_DATE = "date"
        const val MAX_CONCURRENT_TILES = 4

        /** The overview's reads at once, beside the tiles' own [MAX_CONCURRENT_TILES]. */
        const val OVERVIEW_CONCURRENT_READS = 2

        /**
         * How long loaded values stay good. Long enough to cover leaving the dashboard and
         * coming back, short enough that a genuinely new reading appears without the user
         * wondering why it has not. Anything the values depend on invalidates them regardless.
         */
        const val CACHE_TTL_MS = 30_000L

        /**
         * With "fewer requests": each return within 30 s cost a full reload, about 260 calls on
         * the owner's dashboard of 37 tiles (01.12.2026), against a quota of 2,000 in 15
         * minutes. Pulling the page down still reads at once.
         */
        const val FEWER_READS_TTL_MS = 5 * 60_000L

        /**
         * Types whose figure grows with the clock, with no record written: basal energy is
         * derived from height and weight for every hour, and total calories include it. Read
         * on every load, whatever the changes say.
         */
        val GROWS_WITHOUT_RECORDS = setOf("BasalMetabolicRateRecord", "TotalCaloriesBurnedRecord")

        /** What active minutes are found from; see `health/ActiveMinutes.kt`. */
        val ACTIVE_TYPES = setOf("HeartRateRecord", "StepsRecord", "ExerciseSessionRecord", "DistanceRecord", "RestingHeartRateRecord")

        /** How far back a carried reading may come from. */
        const val CARRY_DAYS = 365L

        /** Trailing window for a curve tile. */
        const val CURVE_HOURS = 4L

        /** read() returns newest-first, so one record is the latest reading. */
        const val LATEST_ONLY = 1

        /** Workouts a tall tile draws the chosen curve for; one row has room for one. */
        const val MAX_COMPANION_SESSIONS = 2

        /** The active-minutes tile's window: the week up to the day shown, as the guideline's. */
        const val ACTIVE_DAYS = 7

        /** The tiles that are no type's, of which the dashboard holds one each. */
        val SINGLE_TILES = setOf(Tile.INSIGHTS, Tile.CYCLE, Tile.ACTIVE, Tile.OVERVIEW)
    }
}

/**
 * Runs a tile's reads, remembering whether one threw.
 *
 * `runCatching` turned a refused read into the same null as an empty day, and swallowed
 * cancellation as well; here a failure is noted and cancellation passes through.
 */
private class Reads {
    var failed = false
        private set

    suspend fun <T> attempt(read: suspend () -> T): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Dashboard", "read failed: ${e.javaClass.name}: ${e.message?.take(160)}")
        failed = true
        null
    }
}

/** How far back Health Connect reads without the history permission. */
private const val HISTORY_FREE_DAYS = 30L
