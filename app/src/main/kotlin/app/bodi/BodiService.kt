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
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.ContactsContract.CommonDataKinds.Phone as PhoneColumns
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import app.bodi.core.Bodi
import app.bodi.core.Body
import app.bodi.core.Contact
import app.bodi.core.Device
import app.bodi.core.assist.Missed
import app.bodi.core.assist.Note
import app.bodi.core.assist.VoiceChoice
import app.bodi.core.assist.Voices
import app.bodi.core.claims.Moments
import app.bodi.core.claims.WebLookup
import app.bodi.core.life.Reminder
import app.bodi.core.live.Live
import app.bodi.core.live.Stage
import app.bodi.core.note.Quietly
import app.bodi.core.safety.PrivateApps
import app.bodi.core.screen.UiNode
import app.bodi.core.wake.Doorman
import app.bodi.core.wake.VoicePrint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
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
        if (live == null && !talking && !asking && voice?.speaking != true && voice?.listening != true && bodi?.busy != true && overlay?.typing != true) overlay?.rest() else tidyIn(2000)
    }
    private fun tidyIn(ms: Long) { main.removeCallbacks(tidy); main.postDelayed(tidy, ms) }

    private val appsChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { scope.launch { runCatching { phone?.learnApps() } } }
    }
    private val screenChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            screenOn = i.action != Intent.ACTION_SCREEN_OFF
            if (!screenOn) lit = false
            // Whatever was on the card is not for whoever picks the phone up next.
            if (!screenOn && !talking && bodi?.busy != true) { overlay?.clear(); if (live == null) overlay?.rest() }
            arm()
        }
    }
    /** Earbuds came out. What was going into the owner's ears must not carry on out loud. */
    private val pulledOut = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { voice?.hush(); ears?.hush() }
    }
    /** Runs once the words have stood still for a moment, well before the recogniser is sure the sentence is over. */
    private var soFar = ""
    private val settled = Runnable { bodi?.overhear(soFar) }

    override fun onServiceConnected() {
        val app = App.of(this)
        val o = Overlay(this, this).also { overlay = it }
        val p = AndroidPhone(this, o::makeRoom) { photo, block -> withContext(Dispatchers.Main) { o.aside(photo, block) } }.also { phone = it }
        voice = Voice(this, this)
        bodi = Bodi(scope, p, this, app.store, app.settings::llm, privateApps, WebLookup(), moments, connections = app.connections)
        accessibilityButtonController.registerAccessibilityButtonCallback(shortcut)
        scope.launch { runCatching { p.learnApps() } }
        val changed = IntentFilter().apply { addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package") }
        ContextCompat.registerReceiver(this, appsChanged, changed, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, screenChanged, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, pulledOut, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        wake = WakeListener(this, { buds.linked }, ::calledBy) { main.postDelayed({ arm() }, 5_000) }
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
        runCatching { unregisterReceiver(appsChanged); unregisterReceiver(pulledOut); unregisterReceiver(screenChanged) }
        wake?.stop(); WakeService.set(this, false)
        accessibilityButtonController.unregisterAccessibilityButtonCallback(shortcut)
        quiet(false)
        live?.end(); scope.cancel(); voice?.close(); overlay?.close(); buds.unlink(); if (upright.isHeld) upright.release()
        super.onDestroy()
    }

    // ---- Talking ------------------------------------------------------------------------

    override fun orbTapped() {
        val v = voice ?: return
        if (lender.lent) { bodi?.noteDone(); return }
        if (samples != null) { samples = null; return speak("Okay, let's do that another time.") }
        // Anyone could have tapped it.
        vouch = false
        overlay?.wake(); tidyIn(TIDY)
        when {
            live != null -> hangUpLive()
            v.speaking -> { v.hush(); talking = true; begin() }
            v.listening -> { talking = false; v.stopListening(); mood(); tidyIn(1500) }
            else -> { talking = true; silences = 0; begin() }
        }
    }

    // ---- A live conversation ---------------------------------------------------------------

    private var live: Live? = null
    private var ears: LiveVoice? = null
    /** Where the last conversation was left, so the next one can go on from there for a while. */
    private var place: Pair<String, Long>? = null
    /** After a failure Bodi takes turns for a while, so that it still answers. */
    private var restUntil = 0L

    /** Someone wants to talk. Live if this phone and AI service can, and otherwise by taking turns. */
    private fun begin(called: Boolean = false) {
        if (live != null) return
        val line = settings.line()?.takeIf { micAllowed() && SystemClock.uptimeMillis() >= restUntil } ?: run {
            val sound = if (called && voice?.takesSound == true) wake?.rest() else null
            if (!called || sound != null) startListening(sound = sound) else main.postDelayed({ if (voice?.listening != true) startListening() }, 200)
            return
        }
        talking = false; asking = false
        voice?.stopListening(); voice?.hush()
        quiet(true); ListenService.pause(true)
        overlay?.clear(); overlay?.status("One moment")
        // The microphone is kept open from "Hey Bodi" until this one is, so no word is lost in between.
        val mine = LiveVoice(this, ::toLive, interrupted = { live?.theySpeak() }, started = { wake?.stop() }, deaf = { overlay?.status("I can't hear anything. Another app may be using the microphone.") },
            owner = print, whose = { WakeListener.models(this).print(it) }, buds = buds).also { ears = it }
        // The voice that said "Hey Bodi" has been checked already.
        if (called) mine.trust()
        sharing = false
        if (called) wake?.handOver(::toLive) else wake?.stop()
        live = bodi?.converse(line, stage, settings.liveVoice, place?.takeIf { SystemClock.uptimeMillis() - it.second < PLACE_MS }?.first)
        // It could not even begin, and has said so.
        if (ears !== mine) { live = null; return }
        if (Build.VERSION.SDK_INT >= 33) second = SecondEar.open(this) { words, still -> live?.quickly(words, still) }
        mood()
        mine.start()
        // The phone may be in a bag, where its own microphone hears little. Android moves the sound over once theirs is open.
        if (settings.handsFree && buds.there && !buds.linked) { reaching = false; buds.link(firmly = true) {} }
        watchVoices.run()
    }

    /** The phone's own recogniser hears the same as the model, sooner. */
    private var second: SecondEar? = null
    private fun toLive(pcm: ByteArray) { live?.hear(pcm); if (Build.VERSION.SDK_INT >= 33 && !sharing) second?.hear(pcm) }

    /** The check-up needs the microphone to itself. */
    private var lent = false
    fun lendMicrophone(on: Boolean) { lent = on; if (on) { live?.end(); stop(); voice?.hush() }; arm() }

    /** How many things Bodi can see on the screen now. */
    suspend fun seesHere(): Int {
        repeat(8) { phone?.screen()?.nodes?.size?.let { if (it > 0) return it }; delay(200) }
        return 0
    }

    private fun hangUpLive() { live?.end(); tidyIn(800) }

    private val stage = object : Stage {
        override fun play(pcm: ByteArray) { ears?.play(pcm) }
        override fun hush() { ears?.hush() }
        override fun ended() { ears?.ended() }
        override fun hold(on: Boolean) { ears?.hold(on) }
        override val playing get() = ears?.playing == true
        // An app can keep a silent player open for hours, and that must not cost the owner their spoken yes.
        override val othersPlaying get() = ears?.othersPlaying == true
        override fun heard(words: String) { if (!hidden) overlay?.status("You: $words") }
        override fun overhear(on: Boolean): String? {
            val e = ears ?: return "Not now."
            if (on && lender.lent) return "Not now. Another app is recording them."
            if (on && e.inEars) return "It plays in their headset, where you can't hear it. Read the words on the screen instead, or offer to watch with them, which is built_in."
            if (on) { sharing = true; spokeAt = SystemClock.uptimeMillis() }
            e.letIn = on
            return null
        }
        override fun overheard(words: String) = this@BodiService.heard(words)
        override fun said(words: String, first: Boolean) { if (!hidden) overlay?.text(if (first) words.trimStart() else words, !first) }
        override fun open() {
            overlay?.status(if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) "Your volume is off, so you won't hear me" else "I'm listening")
            chime(false)
        }
        override fun rest(on: Boolean) {
            if (lender.lent) return
            ears?.lent = on
            overlay?.status(if (on) "Finishing up. I'm not listening" else "I'm listening")
        }
        override fun reconnecting() { overlay?.status("Reconnecting") }
        override fun closed(problem: String?) {
            live?.carryOver?.let { place = it to SystemClock.uptimeMillis() }
            live = null; asking = false
            ears?.let { if (it.gaps > 0) note("the voice ran dry ${it.gaps} times") }
            ears?.stop(); ears = null; vouch = false
            if (Build.VERSION.SDK_INT >= 33) second?.close()
            second = null
            // Otherwise it is kept for the next "Hey Bodi", or closed there.
            if (buds.acting) { buds.unlink(); voice?.through(false) }
            if (problem != null) {
                restUntil = SystemClock.uptimeMillis() + REST_MS
                overlay?.text(problem, false); quiet(true); voice?.say(problem)
                // Still here, one turn at a time.
                talking = true; silences = 0
            } else { quiet(false); ListenService.pause(false); chime(false); tidyIn(1200) }
            overlay?.status(null)
            mood()
        }
        override fun note(what: String) = Diary.note(what)
    }

    /** They wanted a video heard, so from then on it only pauses while Bodi speaks or asks. */
    private var sharing = false
    private var spokeAt = 0L
    private fun share(speaking: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (speaking) spokeAt = now
        // Not between two sentences of the same answer.
        if (speaking || asking || lender.lent) quiet(true) else if (now - spokeAt > BREATH_MS) quiet(false)
    }

    /** Keeps the orb moving with whoever is talking. */
    private val watchVoices: Runnable = Runnable {
        val e = ears ?: return@Runnable
        if (sharing) share(e.playing)
        buds.check(); e.steady = live?.calmly == true
        mood(); overlay?.level(if (e.playing) e.loudness * 4 else e.level * 6)
        main.postDelayed(watchVoices, 60)
    }

    /** Keeps Bodi's ears and mouth shut while WhatsApp records a voice note. */
    private val lender by lazy {
        Lender(
            speaking = { ears?.playing == true || voice?.speaking == true }, open = { ears?.open == true },
            letGo = { ears?.lent = true; ears?.hush(); voice?.hush(); voice?.stopListening(); wake?.stop(); mood() },
            takeBack = { ears?.lent = false; mood() }, buzz = { chime(false) },
        )
    }
    override val quietly: Quietly get() = lender

    private fun startListening(tries: Int = 0, sound: ParcelFileDescriptor? = null) {
        if (lender.lent) { sound?.close(); return }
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
        // A screen that Bodi lit in a bag goes dark again by itself.
        overlay?.keepAwake(bodi?.busy == true || live != null && !lit)
        stayUp(live != null || talking || bodi?.busy == true)
        overlay?.talking = ears?.playing == true || v.speaking
        overlay?.mood(when {
            live != null -> if (ears?.playing == true) Mood.SPEAKING else if (bodi?.busy == true) Mood.WORKING else Mood.LISTENING
            v.speaking -> Mood.SPEAKING; v.listening -> Mood.LISTENING; bodi?.busy == true -> Mood.WORKING; else -> Mood.IDLE
        })
    }

    /** Whenever it goes quiet: carry on the conversation, or tuck the card away. */
    private fun next() {
        val v = voice ?: return
        if (live != null || v.speaking || v.listening || samples != null) return mood()
        // Without a microphone, or while typing, the card and its buttons are enough.
        if ((talking || asking) && micAllowed() && v.canListen && overlay?.typing != true) startListening()
        else { quiet(false); ListenService.pause(false); if (bodi?.busy != true) vouch = false; mood(); tidyIn(TIDY) }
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
        // They may be reading what was just opened. Stop listening once the conversation has clearly ended, to save battery and for privacy.
        if (bodi?.busy != true && !asking && ++silences >= 4) talking = false
        main.postDelayed({ next() }, 250)
    }
    override fun onProblem(message: String) {
        talking = false
        tidyIn(TIDY)
        // A question on the card stays readable and can still be answered by touch.
        if (asking) overlay?.status(message) else { overlay?.text(message, false); voice?.say(message) }
        mood()
    }

    // Pressed while a voice note records, it ends the note. What becomes of it is asked then.
    override fun stop() { if (lender.lent) { bodi?.noteDone(); return }; bodi?.stop(); tidyIn(1500) }
    override fun answer(yes: Boolean) { if (live != null) { bodi?.answer(yes); return }; voice?.stopListening(); bodi?.answer(yes); main.postDelayed({ next() }, 60) }
    override var barPlace: String
        get() = settings.barPlace
        set(v) { settings.barPlace = v }
    override fun typingStarted() { talking = false; voice?.stopListening(); mood() }
    // On a locked phone only the owner's voice counts, and fingers have none.
    override fun typed(text: String) { if (hidden) return; live?.let { overlay?.status("You: $text"); return it.type(text) }; overlay?.wake(); overlay?.status(null); overlay?.clear(); bodi?.hear(text); tidyIn(TIDY) }

    // ---- "Hey Bodi" ------------------------------------------------------------------------

    /** Listens for the phrase whenever it is wanted and the microphone is free. */
    private fun arm() {
        val w = wake ?: return; val v = voice ?: return
        if (lender.lent) return w.stop()
        // It is still handing its sound over until the other microphone is open.
        if (v.listening || live != null) return
        if (lent) return w.stop()
        w.letGo()
        val learning = samples != null && !v.speaking
        val called = SystemClock.uptimeMillis() < summonedUntil
        val waiting = settings.heyBodi && print != null && samples == null && (screenOn || settings.heyWhenScreenOff || called) && !inCall
        // Their microphone stops music, so it stays closed while any plays, and while the phone is in their hand.
        val throughBuds = waiting && settings.handsFree && (!screenOn || called) && (!audio.isMusicActive || buds.linked && v.speaking)
        if (throughBuds) reachBuds() else if ((buds.linked || reaching) && !talking && !v.speaking) { reaching = false; buds.unlink(); v.through(false); w.stop() }
        if (micAllowed() && (learning || waiting)) w.start() else w.stop()
    }

    /** Nothing says when a phone call has ended or another app has let go of the microphone, so look now and then. */
    // WhatsApp may use a headset the way a call does while it records a voice note.
    private val keepArmed: Runnable = Runnable { if (inCall && !(lender.lent && audio.mode == AudioManager.MODE_IN_COMMUNICATION)) live?.end(); buds.check(); arm(); main.postDelayed(keepArmed, 3_000) }
    private val inCall get() = audio.mode.let { it !in FREE && !(buds.acting && it == AudioManager.MODE_IN_COMMUNICATION) }

    private fun keepMicrophone() = WakeService.set(this, settings.heyBodi && print != null && micAllowed())

    /** How often it has answered to its name, and whether it has finished speaking. For tests. */
    internal var answered = 0
    @Volatile private var lastSaid = ""
    internal fun lastAnswer() = lastSaid
    internal val quiet get() = live == null && voice?.speaking != true && !talking && bodi?.busy != true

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
                if (live != null) return
                v.hush(); overlay?.wake(); tidyIn(TIDY); chime(settings.voiceOnly || settings.line() == null)
                talking = true; silences = 0; vouch = true; summonedUntil = 0
                begin(called = true)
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
        live?.end()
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
    override fun locked() = guard.isDeviceLocked
    override var voiceOnly: Boolean
        get() = settings.voiceOnly
        set(v) { settings.voiceOnly = v; if (v) settings.heyWhenScreenOff = true; arm() }

    // ---- With the phone put away ---------------------------------------------------------------

    private val buds by lazy { Earbuds(this) }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val guard by lazy { getSystemService(KeyguardManager::class.java) }
    /** The owner's own voice opened this conversation. */
    internal var vouch = false
    override val vouched get() = vouch && settings.handsFree
    override val dark get() = !power.isInteractive || guard.isKeyguardLocked
    /** What is said is for the owner's ears, and a locked screen can be seen by anyone. */
    private val hidden get() = vouched && locked()
    override val seesNotes get() = NotesService.waiting(this) != null
    private var lit = false

    override suspend fun wakeUp(): Boolean = withContext(Dispatchers.Main) {
        if (locked()) return@withContext false
        if (dark) { lit = !power.isInteractive || lit; LightActivity.light(this@BodiService) }
        // The app behind it needs a moment to come back.
        (!dark).also { if (it && lit) delay(400) }
    }

    /** Without this the processor sleeps in the middle of a sentence once the screen is off. */
    private val upright by lazy { power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bodi:talking").apply { setReferenceCounted(false) } }
    private fun stayUp(on: Boolean) { if (on != upright.isHeld) if (on) upright.acquire(30 * 60_000L) else upright.release() }

    private var reaching = false
    private var reachAgain = 0L
    private fun reachBuds() {
        if (reaching || buds.linked || SystemClock.uptimeMillis() < reachAgain || !buds.there) return
        reaching = true
        buds.link(firmly = false) { ok ->
            reaching = false
            if (!ok) reachAgain = SystemClock.uptimeMillis() + 60_000
            // Started again, now that it can hear through them.
            if (live == null && voice?.listening != true) { voice?.through(ok); wake?.stop(); arm() }
        }
    }

    private var summonedUntil = 0L
    /** The button on a headset. Anyone can press it, so on a locked phone it only makes Bodi listen for the owner. */
    fun summoned() {
        if (!locked() || live != null) return orbTapped()
        if (print == null || !settings.heyBodi) return speak("Unlock your phone first, or teach me your voice in Bodi's settings.")
        summonedUntil = SystemClock.uptimeMillis() + 15_000
        chime(true); arm()
    }

    /** Says something only the owner should hear. Without earbuds it stays silent, unless they never look at the screen. */
    fun whisper(text: String) { if (!inCall && (buds.private() || settings.voiceOnly && !locked())) remindAloud(text) }

    private val news = ArrayList<Note>()
    private val told = LinkedHashMap<String, String>()
    private val tellNews: Runnable = Runnable {
        if (news.isEmpty()) return@Runnable
        if (live != null || talking || voice?.speaking == true || bodi?.busy == true || lender.lent || inCall) { again(); return@Runnable }
        val all = Missed.messages(news.toList(), privateApps); news.clear()
        if (all.isEmpty() || !buds.private()) return@Runnable
        val more = all.size - 2
        speak(all.take(2).joinToString(" ") { "${it.app}: ${Missed.message(it)}" } + if (more > 0) " And $more more." else "")
    }
    private fun again() { main.removeCallbacks(tellNews); main.postDelayed(tellNews, 4_000) }

    override fun report(title: String, text: String) {
        Notify.post(this, title.hashCode(), App.FINDINGS, title, text)
        // Aloud only where nobody else would learn something from it.
        if (!inCall && (buds.private() || !locked())) remindAloud(text)
    }

    /** The time has come for something Bodi was to do by itself. */
    fun due(r: Reminder) { bodi?.due(r) }

    /** A message or notification has just come in. */
    fun arrived(n: Note) {
        // Apps post the same one again and again as they update it.
        if (told[n.title + n.packageName] == n.text) return
        told[n.title + n.packageName] = n.text; if (told.size > 50) told.remove(told.keys.first())
        // Something it deals with by itself is not also read out.
        if (bodi?.noticed(n) == true) return
        if (!n.fromPerson || !settings.readsAloud || !buds.private()) return
        news.removeAll { it.key == n.key }; news.add(0, n); while (news.size > 20) news.removeAt(news.lastIndex)
        main.removeCallbacks(tellNews); main.postDelayed(tellNews, 1_500)
    }

    override val abilities by lazy {
        Talents(this, scope, ask = { if (!dark) MainActivity.askFor(this, it) }, calling = { buds.unlink(); voice?.through(false) }) { words ->
            Notify.post(this, 77, App.FINDINGS, "From Bodi", words); remindAloud(words)
        }
    }

    // ---- Calls -----------------------------------------------------------------------------

    private fun may(vararg p: String) = p.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    @SuppressLint("MissingPermission") // Checked by may().
    override fun call(number: String): Boolean {
        // Without it the phone's own app does the calling, so nobody is stopped to be asked for it.
        if (!may(Manifest.permission.CALL_PHONE)) return false
        // The person on the phone gets the microphone.
        talking = false; main.post { live?.end() }
        return runCatching { getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), null) }.isSuccess
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION") // The replacement is only for apps that take over calling altogether.
    override fun answerCall(): Boolean = may(Manifest.permission.ANSWER_PHONE_CALLS) && audio.mode == AudioManager.MODE_RINGTONE &&
        runCatching { talking = false; main.post { live?.end() }; getSystemService(TelecomManager::class.java).acceptRingingCall() }.isSuccess

    override val maker get() = android.os.Build.MANUFACTURER.orEmpty() to android.provider.Settings.Secure.getInt(contentResolver, "navigation_mode", -1).let { if (it < 0) null else it > 0 }
    override val asksFirst get() = settings.asksFirst
    override val mayWatch get() = !settings.neverWatch

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override fun hangUp(): Boolean = may(Manifest.permission.ANSWER_PHONE_CALLS) && runCatching { getSystemService(TelecomManager::class.java).endCall() }.getOrDefault(false)

    override fun reply(to: Note, text: String) = NotesService.reply(this, to, text)

    // ---- Body: what the brain can use ---------------------------------------------------------

    // Always posted, never run in place, so words arriving from the network keep their order.
    override fun speak(text: String, more: Boolean) {
        main.post {
            val v = voice ?: return@post
            // One voice at a time. In a conversation, that voice is told, and says it in its own way.
            live?.let { if (text.isNotBlank()) it.tell(text); return@post }
            // It would end up in the voice note, so it is only shown.
            if (lender.lent) { if (text.isNotBlank()) overlay?.text(text, more); return@post }
            if (text.isNotEmpty()) { quiet(true); lastSaid = text }
            when {
                more -> { v.stream(text); if (text.isNotEmpty() && !hidden) overlay?.text(text, true) }
                text.isEmpty() -> v.hush()
                else -> { if (!hidden) overlay?.text(text, false); v.say(text) }
            }
            mood()
        }
    }

    override fun status(text: String?) { main.post { if (text != null || live == null) overlay?.status(text); mood(); if (text == null) next() } }
    override fun showQuestion(question: String?, yesNo: Boolean) {
        main.post {
            asking = question != null; askingYesNo = asking && yesNo; overlay?.question(question?.takeUnless { hidden }, yesNo)
            // A video that started since is asked to pause, so that a spoken yes can only be theirs.
            if (askingYesNo && live != null && stage.othersPlaying) { quiet(false); quiet(true) }
        }
    }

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
        // The video needs the sound back.
        if (on) main.post { live?.end() }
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
    override fun hasWhatsApp() = AndroidPhone.whatsApp(packageManager) != null

    override fun waiting(): List<Note>? = NotesService.waiting(this) ?: null.also {
        if (!dark) startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @SuppressLint("Recycle")
    override fun contacts(name: String): List<Contact> {
        if (!may(Manifest.permission.READ_CONTACTS)) return emptyList()
        val everyone = name.isBlank()
        val uri = if (everyone) PhoneColumns.CONTENT_URI else Uri.withAppendedPath(PhoneColumns.CONTENT_FILTER_URI, Uri.encode(name))
        val home = getSystemService(TelephonyManager::class.java).run { simCountryIso.ifEmpty { networkCountryIso } }.ifEmpty { Locale.getDefault().country }.uppercase()
        val found = contentResolver.query(uri, arrayOf(PhoneColumns.DISPLAY_NAME, PhoneColumns.NORMALIZED_NUMBER, PhoneColumns.NUMBER), null, null, null)?.use { c ->
            buildList { while (c.moveToNext() && size < if (everyone) 3000 else 20) {
                // WhatsApp only knows numbers with their country in front, and many are saved without.
                val number = c.getString(1) ?: c.getString(2)?.let { PhoneNumberUtils.formatNumberToE164(it, home) ?: it }
                add(Contact(c.getString(0).orEmpty(), number.orEmpty()))
            } }
        }.orEmpty().filter { it.number.isNotBlank() }
        if (everyone) return found
        return found.filter { it.name.equals(name, true) }.ifEmpty { found }
    }

    override fun mayReadContacts(ask: Boolean) = may(Manifest.permission.READ_CONTACTS).also { if (!it && ask) MainActivity.askForContacts(this) }

    override fun pointAt(node: UiNode) { main.post { overlay?.spotlight(node.bounds.run { RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()) }) } }
    override fun say(instruction: String) = speak("\n$instruction\n", more = true)
    override fun clear() { main.post { overlay?.spotlight(null) } }

    fun heard(text: String) = moments.heard("audio", text, System.currentTimeMillis())
    fun listenResult(ok: Boolean) = speak(if (ok) "I'm watching and listening with you. Ask me anything, any time." else "Okay. I'll follow the words on screen, but I can't hear the sound.")
    /** "Stop" on the notification, or a locked screen, ends all watching, not only the sound. */
    fun listeningEnded() { if (watching) watchWithMe(false) }
    /** Bodi's own app is open, and its buttons must not end up under its own card. */
    fun makeRoom() { if (live == null && !asking && !talking && overlay?.typing != true) overlay?.putAway() }
    fun remindAloud(text: String) { live?.let { return it.tell("Remind them now: $text") }; if (voice?.listening != true && bodi?.busy != true) speak(text) }

    companion object {
        private const val TIDY = 5000L
        /** During a call the microphone belongs to the call. While it rings, "Hey Bodi, answer" must work. */
        private val FREE = setOf(AudioManager.MODE_NORMAL, AudioManager.MODE_RINGTONE)
        private const val SETTLED = 250L
        private const val BREATH_MS = 1_200L
        /** For as long as it is still the same conversation. */
        private const val PLACE_MS = 30 * 60_000L
        private const val REST_MS = 60_000L
        /** The live service, if Bodi is switched on. Same process only. */
        @SuppressLint("StaticFieldLeak") @Volatile var running: BodiService? = null; private set
    }
}
