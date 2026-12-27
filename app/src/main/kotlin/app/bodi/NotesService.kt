package app.bodi

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import app.bodi.core.assist.Note

/** Looks at waiting notifications when the user asks what they missed, and hands new ones over if they want that or have Bodi looking after them. */
class NotesService : NotificationListenerService() {
    override fun onListenerConnected() { running = this }
    override fun onListenerDisconnected() { running = null }
    override fun onDestroy() { running = null; super.onDestroy() }

    /** Kept only until it has been read out, and only if the user wants that. */
    override fun onNotificationPosted(s: StatusBarNotification) {
        val app = App.of(this)
        val orders = app.store.life.orders.isNotEmpty()
        if (!app.settings.readsAloud && !orders || !wanted(this, s) || System.currentTimeMillis() - s.postTime > 60_000) return
        note(this, s)?.takeIf { it.fromPerson || orders }?.let { n -> mainExecutor.execute { BodiService.running?.arrived(n) } }
    }

    companion object {
        /** Notices about the phone itself, which nobody means by "what did I miss". */
        private val SYSTEM = setOf("android", "com.android.systemui")
        @Volatile private var running: NotesService? = null

        /** Null if the user has not allowed it. */
        fun waiting(c: Context): List<Note>? {
            val all = runCatching { running?.activeNotifications }.getOrNull() ?: return null
            return all.filter { wanted(c, it) }.mapNotNull { note(c, it) }
        }

        private fun wanted(c: Context, s: StatusBarNotification) = s.isClearable && s.packageName !in SYSTEM && s.packageName != c.packageName && s.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0

        /** Every line of the chat that the app put in, not only the last. The user's own have nobody's name. */
        private fun lines(x: Bundle): List<String> = runCatching {
            @Suppress("DEPRECATION") val all = x.getParcelableArray(Notification.EXTRA_MESSAGES).orEmpty().filterIsInstance<Bundle>()
            val group = x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
            all.mapNotNull { m ->
                @Suppress("DEPRECATION") val who = (m.getCharSequence("sender") ?: (m.getParcelable<android.os.Parcelable>("sender_person") as? android.app.Person)?.name)?.toString()
                val words = m.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (who == null || words.isEmpty()) null else if (group) "$who: $words" else words
            }
        }.getOrDefault(emptyList())

        private fun note(c: Context, s: StatusBarNotification): Note? {
            val x = s.notification.extras
            fun words(k: String) = x.getCharSequence(k)?.toString()?.trim().orEmpty()
            val title = words(Notification.EXTRA_TITLE); val text = words(Notification.EXTRA_BIG_TEXT).ifEmpty { words(Notification.EXTRA_TEXT) }
            if (title.isEmpty() && text.isEmpty()) return null
            val app = runCatching { c.packageManager.run { getApplicationLabel(getApplicationInfo(s.packageName, 0)).toString() } }.getOrDefault("An app")
            return Note(app, s.packageName, title, text, s.postTime, s.notification.category == Notification.CATEGORY_MESSAGE || x.getString(Notification.EXTRA_TEMPLATE).orEmpty().endsWith("MessagingStyle"), s.key, answer(s) != null, lines(x), x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION), missed(c, s))
        }

        /** Phones before Android 12 don't say so, but there the calling app has little else to tell that can be swept away. */
        private fun missed(c: Context, s: StatusBarNotification) = s.notification.category == "missed_call" || Build.VERSION.SDK_INT < 31 && s.packageName == c.getSystemService(TelecomManager::class.java)?.defaultDialerPackage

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
