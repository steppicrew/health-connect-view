package de.steppicrew.healthconnectview.health

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Release build: there is no call tally. The debug variant counts calls to Health Connect by
 * part of the screen; here every call is a no-op, so nothing is counted or kept.
 */
object CallTally {
    /** No tally to log: the code guarded by it compiles out. */
    const val ACTIVE = false

    /** Names a part of a screen, which release does nothing with. */
    class Part(val name: String) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Part>
    }

    fun note(context: CoroutineContext, kind: String) = Unit

    fun drain(): String = ""
}
