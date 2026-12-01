package de.steppicrew.healthconnectview.health

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Debug build: which part of a screen made the calls to Health Connect, and of what kind.
 * Part names and request kinds only; never a value.
 *
 * Exists twice, like `DebugNav`: the release variant counts nothing and keeps no names, so the
 * tally is absent from release rather than switched off. `verifyNoDebugBackdoor` checks it.
 */
object CallTally {
    /** Whether there is a tally to log; false in release, where the code around it drops out. */
    const val ACTIVE = true

    private val byPart = ConcurrentHashMap<String, AtomicInteger>()
    private val byKind = ConcurrentHashMap<String, AtomicInteger>()

    /** Names the part of a screen the calls made under it belong to. */
    class Part(val name: String) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Part>
    }

    fun note(context: CoroutineContext, kind: String) {
        byPart.getOrPut(context[Part]?.name ?: "?") { AtomicInteger() }.incrementAndGet()
        byKind.getOrPut(kind) { AtomicInteger() }.incrementAndGet()
    }

    /** The busiest parts and kinds since the last call, and starts counting afresh. */
    fun drain(top: Int = 25): String {
        fun list(map: ConcurrentHashMap<String, AtomicInteger>) =
            map.entries.map { it.key to it.value.get() }.sortedByDescending { it.second }.take(top)
                .joinToString("; ") { "${it.first}=${it.second}" }
        val text = "parts: ${list(byPart)} | kinds: ${list(byKind)}"
        byPart.clear()
        byKind.clear()
        return text
    }
}
