package de.steppicrew.healthconnectview.health

import android.health.connect.HealthConnectException
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Health Connect's limit on how often an app may ask, and when it last refused us for it.
 *
 * Health Connect counts every read and aggregate an app sends, each page of a paged read
 * included, and refuses further ones once a rolling window is full: 2,000 reads in 15 minutes
 * and 16,000 in 24 hours in the platform's defaults (AOSP `RateLimiter`, 01.12.2026). The
 * Health Connect app on Android 13 and older is not open source and may allow fewer. A refused
 * read used to look like an empty type ("No data recorded") or like a broken one (Health
 * Connect's own English message), with nothing saying that waiting fixes it -- reported by a
 * user on Android 13, 01.12.2026, who saw almost no figures at all.
 *
 * Only the time of the last refusal is kept: no health data, nothing on disk.
 */
object RateLimit {
    private val refused = MutableStateFlow<Long?>(null)

    /** When Health Connect last refused a request for its quota, in epoch millis; null if never. */
    val lastRefusedAt: StateFlow<Long?> = refused.asStateFlow()

    fun noteRefused(now: Long = System.currentTimeMillis()) {
        refused.value = now
    }

    /** Whether a refusal is recent enough that what failed on screen likely failed for it. */
    fun recentlyRefused(at: Long?, now: Long = System.currentTimeMillis()): Boolean =
        at != null && now - at < RECENT_MS

    /** The longer of the platform's windows that a short wait clears. */
    private const val RECENT_MS = 15 * 60 * 1000L
}

/**
 * Whether this is Health Connect refusing a request because the app asked too often.
 *
 * Two routes reach the app. Where Health Connect is part of Android (14 and later) the client
 * library wraps the platform's [HealthConnectException] with its rate-limit code, which it
 * does not map, in an `IllegalStateException`. The separate Health Connect app on older
 * versions sends a status the library turns into a generic exception carrying only the
 * message: "Request rejected. Rate limited request quota has been exceeded. Please wait until
 * quota has replenished before making further requests." Hence the code where there is one,
 * and the message otherwise.
 */
fun Throwable.isRateLimited(): Boolean = generateSequence(this) { it.cause }.take(MAX_CAUSES).any { e ->
    platformRateLimited(e) || e.message.orEmpty().let { message ->
        RATE_LIMIT_WORDS.any { message.contains(it, ignoreCase = true) }
    }
}

private fun platformRateLimited(e: Throwable): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        e is HealthConnectException &&
        e.errorCode == HealthConnectException.ERROR_RATE_LIMIT_EXCEEDED

/**
 * Whether this is Health Connect refusing a request because the app had left the foreground.
 *
 * Without READ_HEALTH_DATA_IN_BACKGROUND it answers only while the app is on screen: an
 * aggregate then throws "must be in foreground to call aggregate method", a read
 * "Caller does not have permission ... from other applications". Leaving the app while a year
 * loaded left that message on the screen after coming back, until the period was loaded by
 * hand (a user's screenshot, 30.11.2026). Nothing is wrong once the app is back in front, so
 * the screen reads again instead.
 */
fun Throwable.isBackgroundRefusal(): Boolean = generateSequence(this) { it.cause }.take(MAX_CAUSES).any { e ->
    e.message.orEmpty().let { message -> BACKGROUND_WORDS.any { message.contains(it, ignoreCase = true) } }
}

private val BACKGROUND_WORDS = listOf("must be in foreground", "READ_HEALTH_DATA_IN_BACKGROUND", "from other applications")
private val RATE_LIMIT_WORDS = listOf("rate limit", "quota")
private const val MAX_CAUSES = 8
