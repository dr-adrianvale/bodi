package app.bodi

import android.Manifest
import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.RectF
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.ContactsContract.CommonDataKinds.Phone as PhoneColumns
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import app.bodi.core.Bodi
import app.bodi.core.Body
import app.bodi.core.Contact
import app.bodi.core.Device
import app.bodi.core.assist.Note
import app.bodi.core.assist.VoiceChoice
import app.bodi.core.assist.Voices
import app.bodi.core.claims.Moments
import app.bodi.core.claims.WebLookup
import app.bodi.core.life.Reminder
import app.bodi.core.safety.PrivateApps
import app.bodi.core.screen.UiNode
import app.bodi.core.wake.Doorman
import app.bodi.core.wake.VoicePrint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
    private var wake: WakeListener? = null
    private val doorman = Doorman()
    private val settings get() = App.of(this).settings
    /** Read from secure storage once, not every time someone speaks. */
    private var print: FloatArray? = null
    /** Samples of the owner's voice, while learning it. */
    private var samples: MutableList<FloatArray>? = null
    private var screenOn = true

    /** A conversation is open: keep listening between replies. */
    private var talking = false
    private var silences = 0
    private var asking = false
    private var askingYesNo = false
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
    private var hasFocus = false
    @Volatile private var watching = false

    private val shortcut = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(c: AccessibilityButtonController) = orbTapped()
    }
    /** Puts the card away once nothing is happening. Looks again later if something still is, so it never gets left behind. */
    private val tidy: Runnable = Runnable {
        if (!talking && !asking && voice?.speaking != true && voice?.listening != true && bodi?.busy != true && overlay?.typing != true) overlay?.rest() else tidyIn(2000)
    }
    private fun tidyIn(ms: Long) { main.removeCallbacks(tidy); main.postDelayed(tidy, ms) }

    private val appsChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { scope.launch { runCatching { phone?.learnApps() } } }
    }
    private val screenChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            screenOn = i.action != Intent.ACTION_SCREEN_OFF
            // Whatever was on the card is not for whoever picks the phone up next.
            if (!screenOn && !talking && bodi?.busy != true) { overlay?.clear(); overlay?.rest() }
            arm()
        }
    }
    /** Runs once the words have stood still for a moment, well before the recogniser is sure the sentence is over. */
    private var soFar = ""
    private val settled = Runnable { bodi?.overhear(soFar) }

    override fun onServiceConnected() {
        val app = App.of(this)
        val o = Overlay(this, this).also { overlay = it }
        val p = AndroidPhone(this) { photo, block -> withContext(Dispatchers.Main) { o.aside(photo, block) } }.also { phone = it }
        voice = Voice(this, this)
        bodi = Bodi(scope, p, this, app.store, app.settings::llm, privateApps, WebLookup(), moments)
        accessibilityButtonController.registerAccessibilityButtonCallback(shortcut)
        scope.launch { runCatching { p.learnApps() } }
        val changed = IntentFilter().apply { addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package") }
        ContextCompat.registerReceiver(this, appsChanged, changed, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, screenChanged, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        wake = WakeListener(this, ::calledBy) { main.postDelayed({ arm() }, 5_000) }
        print = settings.voicePrint
        running = this
        main.post { keepMicrophone(); keepArmed.run() }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        // Window changes with no package are mostly Bodi's own overlay.
        val from = e.packageName?.toString() ?: return
        if (from == packageName) return
        phone?.onChange()
        if (!watching || e.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        if (privateApps.isPrivate(from)) return
        val source = e.source ?: return
        // Never what someone is typing.
        if (source.isEditable || source.isPassword) return
        source.text?.toString()?.takeIf { it.length > 3 }?.let { moments.caption(from, it, System.currentTimeMillis()) }
    }

    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); overlay?.refit() }

    override fun onInterrupt() { voice?.hush() }

    override fun onDestroy() {
        running = null
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(appsChanged); unregisterReceiver(screenChanged) }
        wake?.stop(); WakeService.set(this, false)
        accessibilityButtonController.unregisterAccessibilityButtonCallback(shortcut)
        quiet(false)
        scope.cancel(); voice?.close(); overlay?.close()
        super.onDestroy()
    }

    // ---- Talking ------------------------------------------------------------------------

    override fun orbTapped() {
        val v = voice ?: return
        if (samples != null) { samples = null; return speak("Okay, let's do that another time.") }
        overlay?.wake(); tidyIn(TIDY)
        when {
            v.speaking -> { v.hush(); talking = true; startListening() }
            v.listening -> { talking = false; v.stopListening(); mood(); tidyIn(1500) }
            else -> { talking = true; silences = 0; startListening() }
        }
    }

    private fun startListening(tries: Int = 0, sound: ParcelFileDescriptor? = null) {
        if (!micAllowed()) return onProblem("I need permission to use the microphone. Open Bodi to turn it on.")
        val alone = quiet(true)
        // Someone in a video saying "okay" must never count as the user's yes. The buttons still work.
        if (askingYesNo && (!alone || audio.isMusicActive)) {
            if (tries < 4) main.postDelayed({ if (askingYesNo && voice?.speaking != true && voice?.listening != true) startListening(tries + 1) }, 300)
            else overlay?.status("Something else is playing, so tap Yes or No")
            sound?.close()
            return
        }
        ListenService.pause(true)
        // Only one of them can have the microphone, unless the sound is being handed over.
        if (sound == null) wake?.stop()
        voice?.listen(sound); mood()
        bodi?.getReady()
    }

    private fun micAllowed() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Asks whatever is playing to pause while Bodi listens or speaks, and lets it carry on afterwards. */
    private fun quiet(on: Boolean): Boolean {
        if (on && !hasFocus) hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!on && hasFocus) { hasFocus = false; audio.abandonAudioFocusRequest(focus) }
        return hasFocus
    }

    private fun mood() {
        val v = voice ?: return
        arm()
        overlay?.keepAwake(bodi?.busy == true)
        overlay?.mood(when { v.speaking -> Mood.SPEAKING; v.listening -> Mood.LISTENING; bodi?.busy == true -> Mood.WORKING; else -> Mood.IDLE })
    }

    /** Whenever it goes quiet: carry on the conversation, or tuck the card away. */
    private fun next() {
        val v = voice ?: return
        if (v.speaking || v.listening || samples != null) return mood()
        // Without a microphone, or while typing, the card and its buttons are enough.
        if ((talking || asking) && micAllowed() && v.canListen && overlay?.typing != true) startListening()
        else { quiet(false); ListenService.pause(false); mood(); tidyIn(TIDY) }
    }

    override fun onWords(text: String) { main.removeCallbacks(settled); silences = 0; overlay?.status(null); overlay?.clear(); bodi?.hear(text); main.postDelayed({ next() }, 60) }
    override fun onPartial(text: String) {
        overlay?.status(text)
        if (text == soFar) return
        soFar = text; main.removeCallbacks(settled); main.postDelayed(settled, SETTLED)
    }
    override fun onLevel(level: Float) { overlay?.level(level) }
    override fun onSpoken() = next()
    override fun onNothingHeard() {
        // Stop listening once the conversation has clearly ended, to save battery and for privacy.
        if (bodi?.busy != true && !asking && ++silences >= 2) talking = false
        main.postDelayed({ next() }, 250)
    }
    override fun onProblem(message: String) {
        talking = false
        tidyIn(TIDY)
        // A question on the card stays readable and can still be answered by touch.
        if (asking) overlay?.status(message) else { overlay?.text(message, false); voice?.say(message) }
        mood()
    }

    override fun stop() { bodi?.stop(); tidyIn(1500) }
    override fun answer(yes: Boolean) { voice?.stopListening(); bodi?.answer(yes); main.postDelayed({ next() }, 60) }
    override fun typingStarted() { talking = false; voice?.stopListening(); mood() }
    override fun typed(text: String) { overlay?.wake(); overlay?.status(null); overlay?.clear(); bodi?.hear(text); tidyIn(TIDY) }

    // ---- "Hey Bodi" ------------------------------------------------------------------------

    /** Listens for the phrase whenever it is wanted and the microphone is free. */
    private fun arm() {
        val w = wake ?: return; val v = voice ?: return
        if (v.listening) return
        w.letGo()
        val learning = samples != null && !v.speaking
        val waiting = settings.heyBodi && print != null && samples == null && (screenOn || settings.heyWhenScreenOff) && audio.mode in FREE
        if (micAllowed() && (learning || waiting)) w.start() else w.stop()
    }

    /** Nothing says when a phone call has ended or another app has let go of the microphone, so look now and then. */
    private val keepArmed: Runnable = Runnable { arm(); main.postDelayed(keepArmed, 3_000) }

    private fun keepMicrophone() = WakeService.set(this, settings.heyBodi && print != null && micAllowed())

    /** How often it has answered to its name, and whether it has finished speaking. For tests. */
    internal var answered = 0
    internal val quiet get() = voice?.speaking != true && !talking && bodi?.busy != true

    /** Someone said "Hey Bodi". */
    internal fun calledBy(who: FloatArray) {
        val v = voice ?: return
        samples?.let { return learn(it, who) }
        val owner = print ?: return
        // Its own voice saying "Hey Bodi" is nobody trying to get in.
        if (v.speaking && VoicePrint.likeness(owner, who) < VoicePrint.SAME) return
        when (doorman.judge(owner, who)) {
            Doorman.Answer.NO -> Unit
            // A locked phone is already asking who is there.
            Doorman.Answer.PROVE_IT -> if (!locked()) ProveActivity.ask(this, "Bodi heard its name, but wasn't sure of the voice") { if (it) { talking = true; bodi?.offerToLearnVoice() } }
            Doorman.Answer.YES -> {
                answered++
                val sound = if (v.takesSound && !v.speaking) wake?.rest() else null
                v.hush(); overlay?.wake(); tidyIn(TIDY); chime(sound == null || settings.voiceOnly)
                talking = true; silences = 0
                // A question is being asked, or the recogniser needs a moment for the chime to end.
                if (sound != null) startListening(sound = sound) else main.postDelayed({ if (!v.listening) startListening() }, 200)
            }
        }
    }

    private fun chime(aloud: Boolean) {
        runCatching { getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE)) }
        if (aloud) runCatching { tones.startTone(ToneGenerator.TONE_PROP_BEEP, 90) }
    }
    private val tones by lazy { ToneGenerator(AudioManager.STREAM_MUSIC, 55) }

    override fun heyBodi(on: Boolean) {
        if (on && print == null) return learnVoice()
        settings.heyBodi = on
        keepMicrophone(); arm()
        speak(if (on) "Okay. Say Hey Bodi whenever you need me." else "Okay. I won't listen for my name. Tap the orb to talk.")
    }

    override fun learnVoice() {
        if (!micAllowed()) return onProblem("I need permission to use the microphone. Open Bodi to turn it on.")
        if (print == null) beginLearning() else changeVoicePrint(::beginLearning)
    }

    /** Someone holding an unlocked phone must not be able to swap the owner's voice for their own. */
    private fun changeVoicePrint(then: () -> Unit) {
        // With no screen lock there is nothing to check against.
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) return then()
        ProveActivity.ask(this, "To change the voice Bodi answers") { if (it) then() else speak("Okay, I'll keep the voice I know.") }
    }

    private fun beginLearning() {
        talking = false; voice?.stopListening(); overlay?.wake()
        samples = ArrayList(); nudges = 0
        speak("Let's learn your voice, so I answer only you. Each time I go quiet, say: Hey Bodi. Five times. Go ahead.")
        nudge()
    }

    private var nudges = 0
    private val nudging = Runnable {
        if (samples == null) return@Runnable
        if (voice?.speaking == true) return@Runnable nudge()
        if (++nudges > 2) { samples = null; speak("Let's try that another time. Say learn my voice when you're ready.") } else { speak("I'm listening. Say: Hey Bodi."); nudge() }
    }
    private fun nudge() { main.removeCallbacks(nudging); main.postDelayed(nudging, 12_000) }

    private fun learn(so: MutableList<FloatArray>, next: FloatArray) {
        if (voice?.speaking == true) return
        nudges = 0; nudge()
        if (!VoicePrint.fits(so, next)) {
            // Perhaps the first one was the odd one out.
            if (so.size == 1) so[0] = next
            return speak("That one sounded different. Again.")
        }
        so += next
        val left = VoicePrint.SAMPLES - so.size
        if (left > 0) return speak(if (left == 1) "Last one." else "Good. $left more.")
        main.removeCallbacks(nudging)
        samples = null
        print = VoicePrint.blend(so).also { settings.voicePrint = it }
        settings.heyBodi = true
        keepMicrophone(); arm()
        speak("Done. From now on, say Hey Bodi and I'll answer you, and only you.")
    }

    val knowsVoice get() = print != null
    internal fun forgetVoice() { print = null; settings.voicePrint = null; settings.heyBodi = false; keepMicrophone(); arm() }
    fun askToForgetVoice() = changeVoicePrint(::forgetVoice)
    fun heySettingsChanged() { keepMicrophone(); arm() }

    /** A lock that only needs a swipe keeps nobody out, so it does not count. */
    override fun locked() = getSystemService(KeyguardManager::class.java).isDeviceLocked
    override var voiceOnly: Boolean
        get() = settings.voiceOnly
        set(v) { settings.voiceOnly = v; if (v) settings.heyWhenScreenOff = true; arm() }

    // ---- Calls -----------------------------------------------------------------------------

    private fun may(vararg p: String) = p.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    @SuppressLint("MissingPermission") // Checked by may().
    override fun call(number: String): Boolean {
        if (!may(Manifest.permission.CALL_PHONE)) { MainActivity.askForCalls(this); return false }
        // The person on the phone gets the microphone.
        talking = false
        return runCatching { getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), null) }.isSuccess
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION") // The replacement is only for apps that take over calling altogether.
    override fun answerCall(): Boolean = may(Manifest.permission.ANSWER_PHONE_CALLS) && audio.mode == AudioManager.MODE_RINGTONE &&
        runCatching { talking = false; getSystemService(TelecomManager::class.java).acceptRingingCall() }.isSuccess

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override fun hangUp(): Boolean = may(Manifest.permission.ANSWER_PHONE_CALLS) && runCatching { getSystemService(TelecomManager::class.java).endCall() }.getOrDefault(false)

    override fun reply(to: Note, text: String) = NotesService.reply(this, to, text)

    // ---- Body: what the brain can use ---------------------------------------------------------

    // Always posted, never run in place, so words arriving from the network keep their order.
    override fun speak(text: String, more: Boolean) {
        main.post {
            val v = voice ?: return@post
            if (text.isNotEmpty()) quiet(true)
            when {
                more -> { v.stream(text); if (text.isNotEmpty()) overlay?.text(text, true) }
                text.isEmpty() -> v.hush()
                else -> { overlay?.text(text, false); v.say(text) }
            }
            mood()
        }
    }

    override fun status(text: String?) { main.post { overlay?.status(text); mood(); if (text == null) next() } }
    override fun showQuestion(question: String?, yesNo: Boolean) { main.post { asking = question != null; askingYesNo = asking && yesNo; overlay?.question(question, yesNo) } }

    override fun speakFaster(faster: Boolean) {
        val s = App.of(this).settings
        s.speechRate *= if (faster) 1.25f else 0.8f
        voice?.rate(s.speechRate)
    }

    override fun changeVoice(): Boolean = Voices.next(voices(), voice?.current.orEmpty())?.let { useVoice(it.id) } ?: false
    fun voices(): List<VoiceChoice> = voice?.choices().orEmpty()
    val currentVoice get() = voice?.current.orEmpty()
    fun useVoice(id: String): Boolean = (voice?.use(id) == true).also { if (it) App.of(this).settings.voice = id }
    /** Only heard, so trying voices does not put a card over the list. */
    fun sample() { quiet(true); voice?.say("Hi, I'm Bodi. This is how I sound.") }

    override fun watchWithMe(on: Boolean) {
        watching = on
        if (on) startActivity(Intent(this, ListenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else { stopService(Intent(this, ListenService::class.java)); moments.clear(); speak("Okay, I've stopped watching.") }
    }

    override fun schedule(reminder: Reminder) = Alarms.set(this, reminder)
    override fun researchSoon() = Work.researchSoon(this)
    override fun device(change: Device): Boolean = runCatching {
        when (change) {
            is Device.Torch -> getSystemService(CameraManager::class.java).run {
                setTorchMode(cameraIdList.first { getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }, change.on)
            }
            is Device.Volume -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (change.up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            is Device.Timer -> startActivity(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, change.seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            is Device.Alarm -> startActivity(
                Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, change.hour).putExtra(AlarmClock.EXTRA_MINUTES, change.minute).putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }.isSuccess
    override fun battery() = getSystemService(BatteryManager::class.java).run { getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) to isCharging }
    override fun hasWhatsApp() = packageManager.getLaunchIntentForPackage("com.whatsapp") != null

    override fun waiting(): List<Note>? = NotesService.waiting(this) ?: null.also {
        startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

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
    /** Bodi's own app is open, and its buttons must not end up under its own card. */
    fun makeRoom() { if (!asking && !talking && overlay?.typing != true) overlay?.putAway() }
    fun remindAloud(text: String) { if (voice?.listening != true && bodi?.busy != true) speak(text) }

    companion object {
        private const val TIDY = 5000L
        /** During a call the microphone belongs to the call. While it rings, "Hey Bodi, answer" must work. */
        private val FREE = setOf(AudioManager.MODE_NORMAL, AudioManager.MODE_RINGTONE)
        private const val SETTLED = 250L
        /** The live service, if Bodi is switched on. Same process only. */
        @SuppressLint("StaticFieldLeak") @Volatile var running: BodiService? = null; private set
    }
}
