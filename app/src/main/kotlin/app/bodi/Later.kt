package app.bodi

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.bodi.core.Researcher
import app.bodi.core.claims.Moment
import app.bodi.core.claims.WebLookup
import app.bodi.core.life.Reminder
import app.bodi.core.life.Saved
import java.time.ZoneId
import java.util.concurrent.TimeUnit

object Notify {
    fun post(c: Context, id: Int, channel: String, title: String, text: String, link: String = "") {
        val open = if (link.isNotBlank()) Intent(Intent.ACTION_VIEW, Uri.parse(link)) else Intent(c, MainActivity::class.java)
        val tap = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Does nothing, safely, if notifications were not allowed.
        c.getSystemService(NotificationManager::class.java).notify(
            id, Notification.Builder(c, channel).setSmallIcon(R.drawable.ic_mark).setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(tap).setAutoCancel(true).build(),
        )
    }
}

object Alarms {
    fun set(c: Context, r: Reminder) {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(c, 0, Intent(c, ReminderReceiver::class.java).setData(Uri.parse("bodi://reminder/${r.id}")), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val at = maxOf(r.at, System.currentTimeMillis() + 1000)
        // Exact timing needs a special permission on Android 12+; without it this can be up to an hour late.
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.data?.lastPathSegment?.toLongOrNull() ?: return
        val store = App.of(c).store
        val r = store.life.reminders.firstOrNull { it.id == id } ?: return
        val saved = r.savedId?.let { s -> store.life.saved.firstOrNull { it.id == s } }
        val verdict = saved?.verdict?.let { "${it.ruling.spoken}. ${it.summary}" }.orEmpty()
        val doer = if (r.task) BodiService.running else null
        if (doer != null) doer.due(r) else Notify.post(c, id.hashCode(), App.REMINDERS, r.about, if (r.task) "Turn Bodi on and ask for this again. It was off when the time came." else verdict, saved?.moment?.link?.takeIf { it.startsWith("https://") }.orEmpty())
        if (!r.task) BodiService.running?.remindAloud("Reminder. ${r.about}. $verdict")
        val next = r.next(System.currentTimeMillis(), ZoneId.systemDefault())
        store.update { l -> l.copy(reminders = l.reminders.mapNotNull { if (it.id == id) next else it }) }
        next?.let { Alarms.set(c, it) }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = App.of(c).store.life.reminders.forEach { Alarms.set(c, it) }
}

object Work {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun researchSoon(c: Context) {
        val job = OneTimeWorkRequestBuilder<ResearchWorker>().setConstraints(online).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES).build()
        WorkManager.getInstance(c).enqueueUniqueWork("research", ExistingWorkPolicy.APPEND_OR_REPLACE, job)
    }

    fun scheduleDaily(c: Context) = WorkManager.getInstance(c).enqueueUniquePeriodicWork(
        "daily", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<DailyWorker>(1, TimeUnit.DAYS).setInitialDelay(6, TimeUnit.HOURS).build(),
    )
}

/** Looks into saved videos when there is a connection, and reports back. */
class ResearchWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val app = App.of(applicationContext)
        Researcher(app.store, app.settings::llm, WebLookup()).run().forEach { s ->
            val v = s.verdict ?: return@forEach
            Notify.post(applicationContext, s.id.hashCode(), App.FINDINGS, "${v.ruling.spoken}: ${s.title}", v.summary)
        }
        return if (app.settings.ready && app.store.life.toResearch().isNotEmpty() && runAttemptCount < 4) Result.retry() else Result.success()
    }
}

/** Once a day: who hasn't been spoken to in a while? Offers, never sends. */
class DailyWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val store = App.of(applicationContext).store
        store.life.dueFriends(System.currentTimeMillis()).take(3).forEach { f ->
            Notify.post(applicationContext, f.name.hashCode(), App.REMINDERS, "Check on ${f.name}?", "It's been a while. Say “check on ${f.name}” and I'll help you write to them.")
        }
        return Result.success()
    }
}

/** Share → Bodi, from TikTok or anywhere. The surest way to save, because it includes the link. */
class ShareActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().take(4000)
        if (text.isNotBlank()) {
            val app = App.of(this)
            val now = System.currentTimeMillis()
            val link = Regex("https?://\\S+").find(text)?.value.orEmpty()
            val title = text.replace(link, "").trim().ifBlank { intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: link }.take(90)
            val id = app.store.newId(now)
            val r = Reminder(id + 1, now + 86_400_000, "Go back to: $title", id)
            app.store.update { it.copy(saved = listOf(Saved(id, now, title, Moment("Shared link", text, link = link))) + it.saved, reminders = it.reminders + r) }
            Alarms.set(this, r); Work.researchSoon(this)
            Toast.makeText(this, "Saved. Bodi will look into it.", Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
