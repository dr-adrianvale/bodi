package app.bodi

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import app.bodi.core.connect.Connections
import app.bodi.core.life.LifeStore
import app.bodi.core.live.GeminiLine
import app.bodi.core.live.Line
import app.bodi.core.llm.Llm
import app.bodi.core.llm.Provider
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class App : Application() {
    val store by lazy { LifeStore(File(filesDir, "life.json")) }
    val settings by lazy { Settings(this) }
    val connections by lazy { Connections({ settings.connections }, { settings.connections = it }) }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(FINDINGS, "Research results", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(LISTENING, "Listening with you", NotificationManager.IMPORTANCE_LOW))
        Work.scheduleDaily(this)
    }

    companion object {
        const val REMINDERS = "reminders"; const val FINDINGS = "findings"; const val LISTENING = "listening"
        fun of(c: Context) = c.applicationContext as App
    }
}

/** Preferences. The AI key and the voice print are encrypted with a key that never leaves this phone's secure hardware. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var provider: Provider
        get() = Provider.entries.firstOrNull { it.name == prefs.getString("provider", null) } ?: Provider.CLAUDE
        set(v) = prefs.edit { putString("provider", v.name) }
    var baseUrl by text("baseUrl")
    var fastModel by text("fastModel")
    var deepModel by text("deepModel")
    var voice by text("voice")
    var heyBodi by flag("heyBodi")
    var heyWhenScreenOff by flag("heyWhenScreenOff")
    var voiceOnly by flag("voiceOnly")
    /** Checks before anything is sent, called, bought or deleted, even if they asked for it. */
    var asksFirst by flag("asksFirst")
    /** Where they left the glass bar, in thousandths of the screen from the middle and from the bottom, or nothing. */
    var barPlace by text("barPlace")
    /** The owner's voice is enough on a locked phone, for what needs no screen, and their earbuds' microphone is used. */
    var handsFree by flag("handsFree")
    /** New messages are read out as they come, but only into earbuds or headphones. */
    var readsAloud by flag("readsAloud")
    var neverWatch by flag("neverWatch")
    /** Off means Bodi goes back to taking turns, using the phone's own speech. */
    var takeTurns by flag("takeTurns")
    var liveVoice: String
        get() = prefs.getString("liveVoice", null) ?: LIVE_VOICES.first()
        set(v) = prefs.edit { putString("liveVoice", v) }

    /** How to reach a model that talks and listens at once, or null if this service has none. */
    fun line(): Line? = lineStandIn ?: if (takeTurns || provider != Provider.GEMINI || !ready) null else apiKey.ifEmpty { null }?.let { GeminiLine(it) }
    internal var lineStandIn: Line? = null

    /** Numbers describing the owner's voice, or null. Kept as safely as the AI key. */
    var voicePrint: FloatArray?
        get() = open("print")?.let { b -> ByteBuffer.wrap(b).asFloatBuffer().let { f -> FloatArray(f.remaining()).also(f::get) } }
        set(v) = seal("print", v?.let { f -> ByteBuffer.allocate(f.size * 4).also { it.asFloatBuffer().put(f) }.array() })
    /** The services they have connected, with what lets Bodi in. */
    var connections: String?
        get() = open("connections")?.let(::String)
        set(v) = seal("connections", v?.toByteArray())
    var speechRate: Float
        get() = prefs.getFloat("rate", 1.05f)
        set(v) = prefs.edit { putFloat("rate", v.coerceIn(0.5f, 3f)) }

    var apiKey: String
        get() = open("key")?.let(::String).orEmpty()
        set(v) { cached = null; seal("key", v.trim().ifEmpty { null }?.toByteArray()) }

    private fun open(name: String): ByteArray? = runCatching {
        val (iv, data) = prefs.getString(name, null)!!.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
        Cipher.getInstance(AES).run { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv)); doFinal(data) }
    }.getOrNull()

    private fun seal(name: String, value: ByteArray?) {
        if (value == null) return prefs.edit { remove(name) }
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val sealed = c.doFinal(value)
        prefs.edit { putString(name, listOf(c.iv, sealed).joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) }) }
    }

    val ready get() = if (provider != Provider.OTHER) prefs.contains("key") else baseUrl.isNotBlank() && fastModel.isNotBlank()

    private var cached: Llm? = null
    fun changed() { cached = null }
    /** Tests answer in the model's place. */
    internal var standIn: Llm? = null

    @Synchronized
    fun llm(): Llm? {
        standIn?.let { return it }
        if (!ready) return null
        return cached ?: provider.connect(apiKey, baseUrl, fastModel, deepModel).also { cached = it }
    }

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("bodi", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("bodi", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun flag(name: String) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getBoolean(name, false)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) = prefs.edit { putBoolean(name, value) }
    }

    private fun text(name: String) = object : kotlin.properties.ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getString(name, "").orEmpty()
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) { prefs.edit { putString(name, value.trim()) }; cached = null }
    }

    companion object {
        private const val AES = "AES/GCM/NoPadding"
        val LIVE_VOICES = listOf("Fola", "Kore", "Puck", "Aoede", "Charon", "Orus")
    }
}
