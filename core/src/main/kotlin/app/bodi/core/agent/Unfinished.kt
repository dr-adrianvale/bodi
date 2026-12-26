package app.bodi.core.agent

import app.bodi.core.safety.Redactor
import kotlinx.serialization.Serializable

/**
 * Everything needed to pick a long task up again: after the conversation with the model has grown too
 * long, after a lost connection or a locked phone, or after Android has closed the app.
 *
 * Codes and card numbers are stripped before anything is kept, and it is deleted once the task is done.
 */
@Serializable
data class Unfinished(
    val id: Long = 0,
    val at: Long = 0,
    val request: String,
    /** The user's own words since then. Only these may widen what a task is allowed to do. */
    val said: List<String> = emptyList(),
    /** The same, with the question each one answered. Questions are the model's words, not the user's. */
    val changes: List<String> = emptyList(),
    val done: List<String> = emptyList(),
    /** The model's own plan and notes. They may repeat strangers' words, so they are never treated as orders. */
    val left: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
) {
    /** The oldest notes give way to new ones once there are too many to be worth reading again each time. */
    fun noting(note: String): Unfinished {
        val all = notes.filterNot { it == note } + Redactor.redact(note.trim()).take(NOTE)
        var room = NOTES
        return copy(notes = all.takeLastWhile { room -= it.length; room >= 0 })
    }

    fun planning(steps: List<String>) = copy(left = steps.map { Redactor.redact(it.trim()).take(200) }.filter { it.isNotEmpty() }.take(20))

    fun safeToKeep() = copy(
        request = Redactor.redact(request), said = said.takeLast(20).map(Redactor::redact), changes = changes.takeLast(20).map(Redactor::redact),
        done = done.takeLast(DONE).map(Redactor::redact),
    )

    companion object {
        const val DONE = 60
        private const val NOTE = 3_000
        private const val NOTES = 9_000
        /** After a day the phone has moved on, and so has the user. */
        const val KEPT_MS = 24 * 3_600_000L
    }
}
