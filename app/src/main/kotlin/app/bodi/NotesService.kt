package app.bodi

import android.app.Notification
import android.content.Context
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
            return Note(app, s.packageName, title, text, s.postTime, s.notification.category == Notification.CATEGORY_MESSAGE)
        }
    }
}
