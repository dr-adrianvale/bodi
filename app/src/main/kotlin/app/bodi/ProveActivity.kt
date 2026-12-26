package app.bodi

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal

/** Asks for a fingerprint, a face or the phone's PIN when a voice alone won't do. */
class ProveActivity : Activity() {
    private val cancel = CancellationSignal()
    private var answered = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val prompt = BiometricPrompt.Builder(this).setTitle("Is it you?").setSubtitle(intent.getStringExtra(WHY).orEmpty())
        if (Build.VERSION.SDK_INT >= 30) prompt.setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) else @Suppress("DEPRECATION") prompt.setDeviceCredentialAllowed(true)
        prompt.build().authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) = done(true)
            override fun onAuthenticationError(code: Int, words: CharSequence) = done(false)
        })
    }

    override fun onDestroy() { cancel.cancel(); done(false); super.onDestroy() }

    private fun done(ok: Boolean) {
        if (answered) return
        answered = true
        waiting?.let { waiting = null; it(ok) }
        finish()
    }

    companion object {
        private const val WHY = "why"
        private var waiting: ((Boolean) -> Unit)? = null

        /** Main thread. A phone with no screen lock has nothing to check against, so [then] hears false. */
        fun ask(c: Context, why: String, then: (Boolean) -> Unit) {
            if (!c.getSystemService(KeyguardManager::class.java).isDeviceSecure) return then(false)
            waiting?.invoke(false); waiting = then
            c.startActivity(Intent(c, ProveActivity::class.java).putExtra(WHY, why).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
