package app.bodi.core.action

import app.bodi.core.screen.Changes
import app.bodi.core.screen.ScreenSnapshot
import kotlinx.coroutines.delay

/**
 * Waits for a screen to answer a press, and no longer than that.
 *
 * Android says when something changes but not when an app has finished. A page counts as ready once it
 * differs from the one before and has been still for a moment, or, if it never is still, once it looks
 * the same twice. News that changes nothing readable is not an answer, so it does not end the wait early.
 */
class Settling(
    private val clock: () -> Long,
    /** How many changes Android has reported, and when the last one came. */
    private val changes: () -> Int,
    private val lastChange: () -> Long,
    private val read: suspend () -> ScreenSnapshot,
) {
    suspend fun settle(before: ScreenSnapshot, timeoutMs: Long): ScreenSnapshot {
        val start = clock(); val seen = changes()
        var last: ScreenSnapshot? = null; var readAt = 0L; var readOf = -1
        while (true) {
            delay(TICK_MS)
            val now = clock(); val waited = now - start
            if (waited >= timeoutMs) return read()
            val news = changes()
            if (news == seen && lastChange() <= before.capturedAtMs) { if (waited >= IDLE_MS) return read(); continue }
            val quiet = now - lastChange() >= QUIET_MS
            if (quiet && readOf != news) {
                val s = read(); readOf = news; readAt = clock(); last = s
                if (Changes.real(before, s) && changes() == news) return s
            } else if (quiet) {
                if (waited >= IDLE_MS) return read()
            } else if (waited >= RESTLESS_MS && now - readAt >= AGAIN_MS) {
                // A video or a moving picture never goes quiet.
                val s = read(); readOf = news; readAt = clock()
                if (Changes.real(before, s) && (last?.structureHash == s.structureHash || waited >= ENOUGH_MS)) return s
                last = s
            }
        }
    }

    companion object {
        const val TICK_MS = 16L
        const val QUIET_MS = 60L
        /** Nothing has happened, and nothing will. */
        const val IDLE_MS = 700L
        const val RESTLESS_MS = 200L
        const val AGAIN_MS = 80L
        const val ENOUGH_MS = 900L
    }
}
