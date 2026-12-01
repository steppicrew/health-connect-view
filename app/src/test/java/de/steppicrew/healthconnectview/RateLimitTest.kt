package de.steppicrew.healthconnectview

import de.steppicrew.healthconnectview.health.RateLimit
import de.steppicrew.healthconnectview.health.isBackgroundRefusal
import de.steppicrew.healthconnectview.health.isRateLimited
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RateLimitTest {
    /** Word for word what the Health Connect app on Android 13 sent, 01.12.2026. */
    private val android13 = "Request rejected. Rate limited request quota has been exceeded. " +
        "Please wait until quota has replenished before making further requests."

    @Test
    fun `the Health Connect app's refusal is recognised by its message`() {
        assertTrue(IllegalStateException(android13).isRateLimited())
    }

    @Test
    fun `a refusal wrapped in another exception is still recognised`() {
        assertTrue(RuntimeException("read failed", IllegalStateException(android13)).isRateLimited())
    }

    @Test
    fun `other failures are not taken for a refusal`() {
        assertFalse(SecurityException("Caller does not have permission").isRateLimited())
        assertFalse(IllegalArgumentException("Either use TimeRangeFilter with LocalDateTime").isRateLimited())
        assertFalse(IllegalStateException().isRateLimited())
    }

    @Test
    fun `a refusal counts as recent for a quarter of an hour`() {
        val at = 1_000_000L
        assertTrue(RateLimit.recentlyRefused(at, now = at + 14 * 60_000))
        assertFalse(RateLimit.recentlyRefused(at, now = at + 16 * 60_000))
        assertFalse(RateLimit.recentlyRefused(null, now = at))
    }

    /** As a user's screenshot showed it after leaving the app mid-load, 30.11.2026. */
    @Test
    fun `a refusal for being in the background is recognised and is not a quota refusal`() {
        val background = IllegalStateException(
            "android.health.connect.HealthConnectException: java.lang.SecurityException: " +
                "de.steppicrew.healthconnectviewmust be in foreground to call aggregate method: " +
                "uid 10013 does not have android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND.",
        )
        assertTrue(background.isBackgroundRefusal())
        assertFalse(background.isRateLimited())
        assertFalse(IllegalStateException(android13).isBackgroundRefusal())
    }
}
