package de.steppicrew.healthconnectview.registry

import androidx.annotation.StringRes
import de.steppicrew.healthconnectview.health.RecordKind
import de.steppicrew.healthconnectview.health.AdaptiveGoalRule
import de.steppicrew.healthconnectview.health.Session

/**
 * How a type is drawn on the dashboard.
 *
 * This is per-type presentation knowledge -- steps read naturally as progress towards a goal,
 * heart rate as a curve -- so it lives in the registry beside the rest of the type's
 * description. Putting it in the dashboard instead would mean branching on the record type in
 * the UI, which is the 40-way branch the registry exists to avoid: one renderer per [Form]
 * serves every type that declares it.
 */
data class TileSpec(
    val form: Form,
    /**
     * Default goal, in the same unit the spec's aggregate is converted to. Only meaningful
     * for [Form.RING] -- a ring with nothing to fill has no meaning -- and only a starting
     * point, since the user can change it. Null means the type has no sensible default.
     */
    val defaultGoal: Double? = null,
    /**
     * The rule an adaptive goal ([adaptiveGoals]) follows, in the same unit as [defaultGoal] and
     * without a floor, which is the user's; null where the type offers no adaptive goal.
     */
    val adaptiveRule: AdaptiveGoalRule? = null,
    /**
     * Default value bands for colouring this type's curve, low to high.
     *
     * A default only: the boundaries that matter are the user's, since a resting heart rate
     * of 48 and one of 70 do not share a scale. The override lives on the tile beside the
     * goal, which is the other per-type number the user sets.
     */
    val defaultZones: ValueZones? = null,
    /**
     * Whether a chart of this type is drawn as a smooth curve rather than straight segments.
     *
     * On by default: a curve reads as a trend, which is what a chart is usually being asked
     * for. The curve is clamped so it cannot leave the range between the two values it joins,
     * so it never invents a reading below zero or above a peak.
     *
     * It is still an interpolation. For counted totals -- steps, floors -- the line between
     * two buckets is drawn rather than measured, which is why the individual points stay
     * marked wherever few enough of them fit.
     */
    val smoothChart: Boolean = true,
    /**
     * Whether individual readings are marked with a dot on the chart.
     *
     * On for the types you take a reading of -- weight, blood pressure, body temperature --
     * where each point is a discrete event someone performed, and the gap between two of them
     * is a fact about the data rather than a line to be followed. The dot says "this was
     * measured here", and the line between merely connects them.
     *
     * Off for continuously sampled quantities -- heart rate, steps, floors -- where a reading
     * is one of thousands and the shape is the whole message. Marking those adds a speck per
     * sample and buries the curve it is meant to annotate.
     */
    val markReadings: Boolean = false,
    /**
     * Whether an intraday chart accumulates through the day rather than showing each bucket
     * on its own.
     *
     * Right for quantities that add up -- steps, floors, distance, calories -- where the
     * question is "how far through the day am I", and the rising line can be read against a
     * goal. Wrong for anything measured rather than counted: cumulative weight or heart rate
     * is meaningless.
     *
     * Only affects the within-a-day view. Across days each bucket is already a daily total,
     * and accumulating those would answer a different question.
     */
    val cumulativeIntraday: Boolean = false,
    /**
     * Whether this quantity is counted in whole units, so its axis may not be stepped in
     * fractions.
     *
     * Steps, floors, beats per minute and a count of sessions are whole things; an axis
     * labelled 78,5 bpm or 2,5 floors claims a precision the measurement does not have. Off by
     * default, because most types here are genuinely continuous -- a weight, a temperature, a
     * blood glucose -- and forcing whole steps onto them flattens the chart: body weight moving
     * inside one kilogram would have a single gridline and no shape at all.
     *
     * Only affects the axis. Values elsewhere are formatted from the reading itself, which
     * carries whatever precision the writing app recorded.
     */
    val integralValues: Boolean = false,
    /**
     * Session kinds shaded behind this type's intraday chart.
     *
     * Sleep behind heart rate explains an overnight trough; an exercise band explains a climb
     * in steps or floors that would otherwise look like an ordinary afternoon. The band is the
     * answer to "why does the line do that", so it belongs on any type whose day has a shape
     * worth explaining. Only meaningful within a day: across weeks the bands would be thinner
     * than the line and say nothing.
     *
     * Empty by default, because a type with no intraday shape gains nothing from a band --
     * see [ACTIVITY_CONTEXT] for the set the movement types share.
     */
    val overlaySessions: Set<Session.Kind> = emptySet(),
    /**
     * Which kind of session this tile counts, for [Form.SESSIONS]. Null for every other form.
     *
     * A session tile is a count and a list rather than one metric charted, so it is a
     * genuinely second shape of tile -- but it stays in the registry rather than becoming a
     * dashboard concept of its own, so the dashboard still never branches on record type.
     */
    val sessionKind: Session.Kind? = null,
    /**
     * When the shown day has no reading, show the latest earlier one, with its date.
     *
     * For measurements taken now and then that describe a state rather than a day: a weight
     * from Monday is still the best answer to "what do I weigh" on Wednesday, where Monday's
     * steps say nothing about Wednesday's. Also for values a writer posts once a day at a time
     * of its own, resting heart rate and HRV, so the morning shows yesterday's rather than a
     * blank. The date always travels with the carried value, so it cannot pass for a reading
     * taken on the day shown.
     */
    val carryLastReading: Boolean = false,
    /**
     * Judged night by night against the wearer's own usual range, as HRV is: a night's value
     * is the mean of the readings taken asleep, a week's is the mean of its nights, and the
     * usual range comes from the four weeks before. See `nightlyHrv` and `hrvDays`.
     */
    val nightlyStatus: Boolean = false,
    /**
     * Measured mostly asleep: a day view shows the night ending that morning by default, taken
     * from the main sleep with an hour either side, rather than midnight to midnight, which cut
     * every night in two (a user's suggestion, 03.12.2026). See `nightWindow`.
     */
    val nightView: Boolean = false,
    /**
     * At most one value a day exists: a resting heart rate, a basal metabolic rate. A day's
     * chart would be one dot on an empty 24-hour axis, so the day window shows the value alone
     * (the headline already has it). Across days the same values are a real series and keep
     * their chart -- the choice is per window, not per type.
     */
    val dailyValue: Boolean = false,
    /**
     * Across days, the four-week rolling mean drawn as a dashed line behind the daily values:
     * the wearer's own level, so a few beats above it show against the day-to-day noise. See
     * `rollingMean`.
     */
    val rollingBaseline: Boolean = false,
    /**
     * Across days, one mean per day of the readings, with the day's spread, rather than every
     * reading: for frequent readings with no aggregate, whose weeks were a solid wall of
     * strokes. See `DailyReadings`.
     */
    val dailyMeans: Boolean = false,
    /**
     * What a personal best is for this type, shown under its chart; null where a type has no
     * best, only readings. See `personalRecord`.
     */
    val personalRecord: RecordKind? = null,
    /**
     * A range from outside the data, drawn behind the chart and named with its source. Never
     * together with [usualRange] on one chart: the two answer different questions.
     */
    val referenceRange: ReferenceRange? = null,
    /**
     * Across days, the wearer's usual range -- the middle half of the 28 days before each
     * point -- drawn behind the series in place of the day's spread and the four-week mean.
     */
    val usualRange: Boolean = false,
    /**
     * Measured now and then -- a weigh-in, a body scan. A day of it is not drawn on a 24-hour
     * axis, where one reading is a lone dot, but as a context strip: the change since the
     * previous reading and the most recent days with one.
     */
    val occasional: Boolean = false,
) {
    /**
     * [defaultZones] against a maximum heart rate: the heart-rate defaults follow it, every
     * other type's stay as they are.
     */
    fun defaultZonesFor(maxHeartRate: Int?): ValueZones? =
        if (defaultZones === ValueZones.DEFAULT_HEART_RATE) ValueZones.heartRate(maxHeartRate) else defaultZones

    enum class Form {
        /** The day's total or latest reading, as a number. The fallback any type can use. */
        NUMBER,

        /** A ring filled to the day's total as a fraction of the goal. Needs an aggregate. */
        RING,

        /** A short curve of recent readings, coloured by its value bands. */
        CURVE,

        /**
         * The day's count of sessions of [sessionKind], with their total duration beneath.
         *
         * A session is a span rather than a reading, so neither a total nor a latest value
         * describes it: "three activities, 1h 40m" is the honest summary of a day's exercise,
         * where a summed duration alone loses that it was three separate things.
         */
        SESSIONS,
    }

    companion object {
        /**
         * Both kinds of session, for the types whose day is shaped by what the user was doing.
         *
         * Named once rather than repeated per type: the reasoning is the same for steps,
         * floors, distance and calories -- a rise in any of them is explained by the activity
         * it happened during, and a flat stretch by the night it happened in.
         */
        val ACTIVITY_CONTEXT: Set<Session.Kind> = setOf(Session.Kind.SLEEP, Session.Kind.EXERCISE)
    }
}

/** A range from outside the data, in the type's shown unit, with the words that name it. */
data class ReferenceRange(val low: Double, val high: Double, @param:StringRes val labelRes: Int)
