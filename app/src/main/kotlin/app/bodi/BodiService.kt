package app.bodi

import android.Manifest
import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract.CommonDataKinds.Phone as PhoneColumns
import android.view.accessibility.AccessibilityEvent
import app.bodi.core.Bodi
import app.bodi.core.Body
import app.bodi.core.Contact
import app.bodi.core.claims.Moments
import app.bodi.core.life.Reminder
import app.bodi.core.safety.PrivateApps
import app.bodi.core.screen.UiNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext

/** Runs while Bodi is switched on. Joins the brain in `core` to the screen, the voice and the overlay. */
class BodiService : AccessibilityService(), Body, Voice.Events, Overlay.Actions {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val moments = Moments()
    private val privateApps = PrivateApps()
    private var phone: AndroidPhone? = null
    private var overlay: Overlay? = null
    private var voice: Voice? = null
    private var bodi: Bodi? = null

    /** A conversation is open: keep listening between replies. */
    private var talking = false
    private var silences = 0
    private var asking = false
    @Volatile private var watching = false

    private val shortcut = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(c: AccessibilityButtonController) = orbTapped()
    }
    private val tidy = Runnable { if (!talking && voice?.speaking != true && bodi?.busy != true) overlay?.hide() }

    override fun onServiceConnected() {
        val app = App.of(this)
        val o = Overlay(this, this).also { overlay = it }
        val p = AndroidPhone(this) { photo, block -> withContext(Dispatchers.Main) { o.aside(photo, block) } }.also { phone = it }
        voice = Voice(this, this)
        bodi = Bodi(scope, p, this, app.store, app.settings::llm, privateApps, moments)
        accessibilityButtonController.registerAccessibilityButtonCallback(shortcut)
        running = this
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.packageName == packageName) return
        phone?.onChange()
        if (!watching || e.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (privateApps.isPrivate(pkg)) return
        val source = e.source ?: return
        // Never what someone is typing.
        if (source.isEditable || source.isPassword) return
        source.text?.toString()?.takeIf { it.length > 3 }?.let { moments.caption(pkg, it, System.currentTimeMillis()) }
    }

    override fun onInterrupt() { voice?.hush() }

    override fun onDestroy() {
        running = null
        accessibilityButtonController.unregisterAccessibilityButtonCallback(shortcut)
        scope.cancel(); voice?.close(); overlay?.close()
        super.onDestroy()
    }

    // ---- Talking ------------------------------------------------------------------------

    override fun orbTapped() {
        val v = voice ?: return
        main.removeCallbacks(tidy)
        when {
            v.speaking -> { v.hush(); talking = true; startListening() }
            v.listening -> { talking = false; v.stopListening(); mood(); main.postDelayed(tidy, 1500) }
            else -> { talking = true; silences = 0; startListening() }
        }
    }

    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return onProblem("I need permission to use the microphone. Open Bodi to turn it on.")
        voice?.listen(); mood()
    }

    private fun mood() {
        val v = voice ?: return
        overlay?.mood(when { v.speaking -> Mood.SPEAKING; v.listening -> Mood.LISTENING; bodi?.busy == true -> Mood.WORKING; else -> Mood.IDLE })
    }

    /** Whenever it goes quiet: carry on the conversation, or tuck the card away. */
    private fun next() {
        val v = voice ?: return
        if (v.speaking || v.listening) return mood()
        if (talking || asking) startListening() else { mood(); main.removeCallbacks(tidy); main.postDelayed(tidy, 5000) }
    }

    override fun onWords(text: String) { silences = 0; overlay?.status(null); bodi?.hear(text); main.postDelayed({ next() }, 60) }
    override fun onPartial(text: String) { overlay?.status(text) }
    override fun onLevel(level: Float) { overlay?.level(level) }
    override fun onSpoken() = next()
    override fun onNothingHeard() {
        // Stop listening once the conversation has clearly ended, to save battery and for privacy.
        if (bodi?.busy != true && !asking && ++silences >= 2) talking = false
        main.postDelayed({ next() }, 250)
    }
    override fun onProblem(message: String) { talking = false; overlay?.text(message, false); voice?.say(message); mood() }

    override fun stop() { bodi?.stop() }
    override fun answer(yes: Boolean) { voice?.stopListening(); bodi?.answer(yes); main.postDelayed({ next() }, 60) }
    override fun typed(text: String) { bodi?.hear(text) }

    // ---- Body: what the brain can use ---------------------------------------------------------

    // Always posted, never run in place, so words arriving from the network keep their order.
    override fun speak(text: String, more: Boolean) {
        main.post {
            val v = voice ?: return@post
            when {
                more -> { v.stream(text); if (text.isNotEmpty()) overlay?.text(text, true) }
                text.isEmpty() -> v.hush()
                else -> { overlay?.text(text, false); v.say(text) }
            }
            mood()
        }
    }

    override fun status(text: String?) { main.post { overlay?.status(text); mood(); if (text == null) next() } }
    override fun showQuestion(question: String?, yesNo: Boolean) { main.post { asking = question != null; overlay?.question(question, yesNo) } }

    override fun speakFaster(faster: Boolean) {
        val s = App.of(this).settings
        s.speechRate *= if (faster) 1.25f else 0.8f
        voice?.rate(s.speechRate)
    }

    override fun watchWithMe(on: Boolean) {
        watching = on
        if (on) startActivity(Intent(this, ListenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else { stopService(Intent(this, ListenService::class.java)); moments.clear(); speak("Okay, I've stopped watching.") }
    }

    override fun schedule(reminder: Reminder) = Alarms.set(this, reminder)
    override fun researchSoon() = Work.researchSoon(this)
    override fun hasWhatsApp() = packageManager.getLaunchIntentForPackage("com.whatsapp") != null

    @SuppressLint("Recycle")
    override fun contacts(name: String): List<Contact> {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val uri = Uri.withAppendedPath(PhoneColumns.CONTENT_FILTER_URI, Uri.encode(name))
        val found = contentResolver.query(uri, arrayOf(PhoneColumns.DISPLAY_NAME, PhoneColumns.NORMALIZED_NUMBER, PhoneColumns.NUMBER), null, null, null)?.use { c ->
            buildList { while (c.moveToNext() && size < 20) add(Contact(c.getString(0).orEmpty(), c.getString(1) ?: c.getString(2).orEmpty())) }
        }.orEmpty().filter { it.number.isNotBlank() }
        return found.filter { it.name.equals(name, true) }.ifEmpty { found }
    }

    override fun pointAt(node: UiNode) { main.post { overlay?.spotlight(node.bounds.run { RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()) }) } }
    override fun say(instruction: String) = speak("\n$instruction\n", more = true)
    override fun clear() { main.post { overlay?.spotlight(null) } }

    fun heard(text: String) = moments.heard("audio", text, System.currentTimeMillis())
    fun listenResult(ok: Boolean) = speak(if (ok) "I'm watching and listening with you. Ask me anything, any time." else "Okay. I'll follow the words on screen, but I can't hear the sound.")
    /** "Stop" on the notification, or a locked screen, ends all watching, not only the sound. */
    fun listeningEnded() { if (watching) watchWithMe(false) }
    fun remindAloud(text: String) { if (voice?.listening != true && bodi?.busy != true) speak(text) }

    companion object {
        /** The live service, if Bodi is switched on. Same process only. */
        @SuppressLint("StaticFieldLeak") @Volatile var running: BodiService? = null; private set
    }
}
