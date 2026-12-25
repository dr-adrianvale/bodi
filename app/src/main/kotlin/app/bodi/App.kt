package app.bodi

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import app.bodi.core.life.LifeStore
import app.bodi.core.llm.ClaudeLlm
import app.bodi.core.llm.Llm
import app.bodi.core.llm.OpenAiStyleLlm
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class App : Application() {
    val store by lazy { LifeStore(File(filesDir, "life.json")) }
    val settings by lazy { Settings(this) }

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

enum class Provider(val title: String, val baseUrl: String, val fast: String, val deep: String) {
    CLAUDE("Claude", "", ClaudeLlm.FAST_MODEL, ClaudeLlm.DEEP_MODEL),
    OTHER("Other", "", "", "");
}

/** Preferences. The AI key is encrypted with a key that never leaves this phone's secure hardware. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var provider: Provider
        get() = Provider.entries.firstOrNull { it.name == prefs.getString("provider", null) } ?: Provider.CLAUDE
        set(v) = prefs.edit { putString("provider", v.name) }
    var baseUrl by text("baseUrl")
    var fastModel by text("fastModel")
    var deepModel by text("deepModel")
    var speechRate: Float
        get() = prefs.getFloat("rate", 1.05f)
        set(v) = prefs.edit { putFloat("rate", v.coerceIn(0.5f, 3f)) }

    var apiKey: String
        get() = runCatching {
            val (iv, data) = prefs.getString("key", null)!!.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
            Cipher.getInstance(AES).run { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv)); String(doFinal(data)) }
        }.getOrDefault("")
        set(v) {
            cached = null
            if (v.isBlank()) return prefs.edit { remove("key") }
            val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, secret()) }
            val sealed = c.doFinal(v.trim().toByteArray())
            prefs.edit { putString("key", listOf(c.iv, sealed).joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) }) }
        }

    val ready get() = if (provider == Provider.CLAUDE) prefs.contains("key") else baseUrl.isNotBlank() && fastModel.isNotBlank()

    private var cached: Llm? = null
    fun changed() { cached = null }

    @Synchronized
    fun llm(): Llm? {
        if (!ready) return null
        return cached ?: when (provider) {
            Provider.CLAUDE -> apiKey.takeIf { it.isNotEmpty() }?.let { ClaudeLlm(it, fastModel.ifBlank { Provider.CLAUDE.fast }, deepModel.ifBlank { Provider.CLAUDE.deep }) }
            Provider.OTHER -> OpenAiStyleLlm(apiKey, baseUrl, fastModel, deepModel.ifBlank { fastModel })
        }.also { cached = it }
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

    private fun text(name: String) = object : kotlin.properties.ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getString(name, "").orEmpty()
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) { prefs.edit { putString(name, value.trim()) }; cached = null }
    }

    private companion object { const val AES = "AES/GCM/NoPadding" }
}
