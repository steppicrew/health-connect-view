package de.steppicrew.healthconnectview.ui

import de.steppicrew.healthconnectview.health.isBackgroundRefusal
import de.steppicrew.healthconnectview.health.isRateLimited

/**
 * Screen state.
 *
 * [Empty] and [NoPermission] are deliberately distinct: "you have not granted access" and
 * "access is granted but there is nothing here" need different explanations and different
 * actions, and conflating them makes the app look broken when it is merely unauthorised.
 */
sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data object NoPermission : UiState<Nothing>
    data object Empty : UiState<Nothing>
    /**
     * A read that failed. [rateLimited] where Health Connect refused it because the app had
     * asked too often: then waiting fixes it, and the screen says so instead of showing
     * Health Connect's own English message. [backgrounded] where it was refused because the
     * app had left the foreground: the screen reads again when it is back.
     */
    data class Error(
        val message: String,
        val rateLimited: Boolean = false,
        val backgrounded: Boolean = false,
    ) : UiState<Nothing> {
        companion object {
            fun of(e: Throwable): Error =
                Error(e.message ?: e.javaClass.simpleName, e.isRateLimited(), e.isBackgroundRefusal())
        }
    }
    data class Data<T>(val value: T) : UiState<T>
}

/** A failure that coming back to the app clears, so a resume should read again. */
val UiState<*>.retryOnResume: Boolean get() = this is UiState.Error && backgrounded
