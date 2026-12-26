package app.bodi

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.bodi.core.assist.Note

/** Looks at waiting notifications when the user asks what they missed. Keeps none of them. */
class NotesService : NotificationListenerService() {
    override fun onListenerConnected() { running = this }
    override fun onListenerDisconnected() { running = null }
    override fun onDestroy() { running = null; super.onDestroy() }

    companion object {
        /** Notices about the phone itself, which nobody means by "what did I miss". */
        private val SYSTEM = setOf("android", "com.android.systemui")
        @Volatile private var running: NotesService? = null

        /** Null if the user has not allowed it. */
        fun waiting(c: Context): List<Note>? {
            val all = runCatching { running?.activeNotifications }.getOrNull() ?: return null
            return all.filter { it.isClearable && it.packageName !in SYSTEM && it.packageName != c.packageName && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }.mapNotNull { note(c, it) }
        }

        private fun note(c: Context, s: StatusBarNotification): Note? {
            val x = s.notification.extras
            fun words(k: String) = x.getCharSequence(k)?.toString()?.trim().orEmpty()
            val title = words(Notification.EXTRA_TITLE); val text = words(Notification.EXTRA_BIG_TEXT).ifEmpty { words(Notification.EXTRA_TEXT) }
            if (title.isEmpty() && text.isEmpty()) return null
            val app = runCatching { c.packageManager.run { getApplicationLabel(getApplicationInfo(s.packageName, 0)).toString() } }.getOrDefault("An app")
            return Note(app, s.packageName, title, text, s.postTime, s.notification.category == Notification.CATEGORY_MESSAGE, s.key, answer(s) != null)
        }

        private fun answer(s: StatusBarNotification) = s.notification.actions?.firstOrNull { a -> a.actionIntent != null && a.remoteInputs?.any { it.allowFreeFormInput } == true }

        /** Uses the app's own reply box in the notification. False unless it is still from the same person, saying the same thing. */
        fun reply(c: Context, to: Note, words: String): Boolean = runCatching {
            val s = running!!.activeNotifications.first { it.key == to.key }
            check(note(c, s)?.let { it.title == to.title && it.text == to.text } == true)
            val action = answer(s)!!
            val filled = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            RemoteInput.addResultsToIntent(action.remoteInputs, filled, Bundle().apply { action.remoteInputs.filter { it.allowFreeFormInput }.forEach { putCharSequence(it.resultKey, words) } })
            action.actionIntent.send(c, 0, filled)
        }.isSuccess
    }
}
