package app.bodi

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.app.SearchManager
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.content.ComponentName
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import app.bodi.core.Contact
import app.bodi.core.skill.Abilities
import app.bodi.core.skill.Appointment
import app.bodi.core.skill.Made
import app.bodi.core.skill.Music
import app.bodi.core.skill.Studio
import app.bodi.core.skill.Watched
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import java.util.UUID

/** What Bodi's skills are made of on Android. None of it opens an app, except calling on WhatsApp and asking for a song. */
class Talents(private val context: Context, private val scope: CoroutineScope, private val ask: (Array<String>) -> Unit, private val calling: () -> Unit, private val done: (String) -> Unit) : Abilities {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val telephony = context.getSystemService(TelephonyManager::class.java)
    private fun may(vararg p: String) = p.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    // ---- Calendar ---------------------------------------------------------------------------

    private fun calendar(asking: Boolean) = may(*CALENDAR).also { if (!it && asking) ask(CALENDAR) }

    override fun appointments(from: Long, to: Long, ask: Boolean): List<Appointment>? {
        if (!calendar(ask)) return null
        val here = ZoneId.systemDefault()
        // An event for a whole day is kept as a day in London, whatever the time here.
        fun local(t: Long) = Instant.ofEpochMilli(t).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(here).toInstant().toEpochMilli()
        val i = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, from - DAY); ContentUris.appendId(it, to + DAY) }.build()
        val columns = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION)
        val seen = "${CalendarContract.Instances.VISIBLE} = 1 AND (${CalendarContract.Instances.STATUS} IS NULL OR ${CalendarContract.Instances.STATUS} != ${CalendarContract.Instances.STATUS_CANCELED})"
        return runCatching {
            context.contentResolver.query(i, columns, seen, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                buildList { while (c.moveToNext() && size < 300) {
                    val whole = c.getInt(3) == 1; val begin = c.getLong(1).let { if (whole) local(it) else it }; val end = c.getLong(2).let { if (whole) local(it) else it }
                    if (begin < to && (end > from || begin >= from)) add(Appointment(c.getString(0).orEmpty(), begin, end, whole, c.getString(4).orEmpty()))
                } }
            }
        }.getOrNull().orEmpty()
    }

    override fun add(a: Appointment, remindMinutes: Int): Boolean? {
        if (!calendar(true)) return null
        return runCatching {
            val c = CalendarContract.Calendars.CONTENT_URI
            val id = context.contentResolver.query(c, arrayOf(CalendarContract.Calendars._ID), "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR} AND ${CalendarContract.Calendars.VISIBLE} = 1", null,
                "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars._ID} ASC")?.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return false
            val event = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, id); put(CalendarContract.Events.TITLE, a.title); put(CalendarContract.Events.DTSTART, a.from); put(CalendarContract.Events.DTEND, a.to)
                put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id); if (a.place.isNotEmpty()) put(CalendarContract.Events.EVENT_LOCATION, a.place)
            }) ?: return false
            if (remindMinutes > 0) context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, ContentUris.parseId(event)); put(CalendarContract.Reminders.MINUTES, remindMinutes); put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            })
            true
        }.getOrDefault(false)
    }

    // ---- Texts and calls -----------------------------------------------------------------------

    @Suppress("DEPRECATION") // The new names came with Android 15.
    override val texts get() = telephony.isSmsCapable && telephony.simState == TelephonyManager.SIM_STATE_READY && may(Manifest.permission.SEND_SMS)
    @Suppress("DEPRECATION")
    override val line get() = telephony.isVoiceCapable

    override suspend fun text(number: String, words: String): Boolean? {
        if (!texts) return false
        val went = CompletableDeferred<Boolean>(); val name = "app.bodi.TEXT.${UUID.randomUUID()}"
        val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts = runCatching { sms.divideMessage(words) }.getOrNull() ?: return false
        var left = parts.size
        val answer = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { if (resultCode != Activity.RESULT_OK) went.complete(false) else if (--left == 0) went.complete(true) } }
        ContextCompat.registerReceiver(context, answer, IntentFilter(name), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val back = parts.indices.map { PendingIntent.getBroadcast(context, it, Intent(name).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT) }
            if (runCatching { sms.sendMultipartTextMessage(number, null, parts, ArrayList(back), null) }.isFailure) return false
            return withTimeoutOrNull(20_000) { went.await() }
        } finally { runCatching { context.unregisterReceiver(answer) } }
    }

    /** WhatsApp leaves a line in the contacts of everyone who has it, which begins a call when opened. */
    override suspend fun callOnWhatsApp(who: Contact, video: Boolean): Boolean? {
        val app = AndroidPhone.whatsApp(context.packageManager) ?: return null
        if (!may(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)) return null
        val type = "vnd.android.cursor.item/vnd.$app." + if (video) "video.call" else "voip.call"
        val digits = who.number.filter(Char::isDigit)
        val id = runCatching {
            context.contentResolver.query(ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data._ID, ContactsContract.Data.DATA1), "${ContactsContract.Data.MIMETYPE} = ?", arrayOf(type), null)?.use { c ->
                var found: Long? = null
                while (found == null && c.moveToNext()) if (c.getString(1).orEmpty().substringBefore('@').filter(Char::isDigit) == digits) found = c.getLong(0)
                found
            }
        }.getOrNull() ?: return null
        val go = Intent(Intent.ACTION_VIEW).setDataAndType(ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, id), type).setPackage(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // The microphone has to be free for the call.
        calling()
        if (runCatching { context.startActivity(go) }.isFailure) return null
        return withTimeoutOrNull(8_000) { while (audio.mode != AudioManager.MODE_IN_COMMUNICATION) delay(100); true } ?: false
    }

    // ---- Music -----------------------------------------------------------------------------------

    /** Seen only with permission to read notifications. */
    private fun players(): List<MediaController> = runCatching { context.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(context, NotesService::class.java)) }.getOrDefault(emptyList())

    override fun music(what: Music): Boolean {
        val key = when (what) { Music.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY; Music.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE; Music.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT; Music.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS }
        return runCatching { audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)); audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)) }.isSuccess
    }

    override fun play(what: String): Boolean {
        // An app that is already open can be asked without the screen.
        players().firstOrNull { (it.playbackState?.actions ?: 0) and PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L }?.let { it.transportControls.playFromSearch(what, null); return true }
        val go = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*").putExtra(SearchManager.QUERY, what).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (go.resolveActivity(context.packageManager) == null || context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) return false
        return runCatching { context.startActivity(go) }.isSuccess
    }

    override fun playing(): String? = players().firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }.let { it ?: players().firstOrNull() }?.metadata?.let { m ->
        listOfNotNull(m.getString(MediaMetadata.METADATA_KEY_TITLE), m.getString(MediaMetadata.METADATA_KEY_ARTIST)).filter { it.isNotBlank() }.joinToString(" by ").ifEmpty { null }
    }

    // ---- Pictures and videos -----------------------------------------------------------------------

    private val workshop = Workshop(context)

    /** A long video goes on being made after the conversation is over, and the user is told when it is ready. */
    @SuppressLint("WakelockTimeout")
    override suspend fun make(what: Studio): Made? {
        val need = if (Build.VERSION.SDK_INT < 33) READ_OLD else if (what.of == Studio.Kind.VIDEO) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_MEDIA_IMAGES
        if (!may(need) && !(Build.VERSION.SDK_INT >= 34 && may(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))) { ask(arrayOf(need)); return null }
        var waiting = true
        val job = scope.async {
            val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bodi:studio").apply { acquire(LONGEST) }
            val made = try { withTimeoutOrNull(LONGEST) { workshop.make(what) } ?: Made("That took too long, so I stopped. Nothing was changed.") } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Diary.note("studio: ${e.javaClass.simpleName}"); Made("That didn't work on this phone. Nothing was changed.")
            } catch (_: OutOfMemoryError) { Made("That was too large for this phone's memory. Try fewer or shorter ones.") } finally { if (awake.isHeld) awake.release() }
            if (!waiting) done(made.words)
            made
        }
        try { withTimeoutOrNull(PATIENCE) { job.await() }?.let { return it } } finally { waiting = false }
        return Made("It is being made, which can take a few minutes. They can carry on or put the phone away: Bodi says when it is ready. Don't start it again.")
    }

    override suspend fun watch(skip: Int): Watched? {
        val need = if (Build.VERSION.SDK_INT < 33) READ_OLD else Manifest.permission.READ_MEDIA_VIDEO
        if (!may(need) && !(Build.VERSION.SDK_INT >= 34 && may(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))) { ask(arrayOf(need)); return null }
        return try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { workshop.watch(skip) } } catch (_: OutOfMemoryError) { Watched("That video is too large for this phone's memory.") }
    }

    companion object {
        private const val DAY = 86_400_000L
        private const val PATIENCE = 20_000L
        private const val LONGEST = 20 * 60_000L
        private const val READ_OLD = Manifest.permission.READ_EXTERNAL_STORAGE
        val CALENDAR = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        val MEDIA = if (Build.VERSION.SDK_INT < 33) arrayOf(READ_OLD) else arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES)
    }
}

/** Android's own calendar says that something in it is about to begin. */
class CalendarReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != CalendarContract.ACTION_EVENT_REMINDER || c.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return
        val service = BodiService.running ?: return
        // Any app can send this, so nothing in it is believed: what is said comes from the calendar itself.
        val now = System.currentTimeMillis()
        val due = runCatching {
            c.contentResolver.query(CalendarContract.CalendarAlerts.CONTENT_URI, arrayOf(CalendarContract.CalendarAlerts.TITLE, CalendarContract.CalendarAlerts.BEGIN, CalendarContract.CalendarAlerts.ALL_DAY),
                "${CalendarContract.CalendarAlerts.ALARM_TIME} BETWEEN ? AND ? AND ${CalendarContract.CalendarAlerts.STATE} != ${CalendarContract.CalendarAlerts.STATE_DISMISSED}", arrayOf("${now - 90_000}", "$now"), null)?.use { a ->
                buildList { while (a.moveToNext() && size < 5) add(Triple(a.getString(0).orEmpty(), a.getLong(1), a.getInt(2) == 1)) }
            }
        }.getOrNull().orEmpty().distinct()
        for ((title, begin, whole) in due) {
            val minutes = (begin - now + 30_000) / 60_000
            service.whisper("${title.ifBlank { "Something in your calendar" }}, " + if (whole) "today." else if (minutes < 1) "now." else if (minutes < 90) "in $minutes ${if (minutes == 1L) "minute" else "minutes"}." else "at ${android.text.format.DateFormat.getTimeFormat(c).format(begin)}.")
        }
    }
}
