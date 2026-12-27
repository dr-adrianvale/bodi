package app.bodi

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** The assistant button on a headset, or on the phone if the user made Bodi its assistant. */
class SummonActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setShowWhenLocked(true)
        BodiService.running?.summoned() ?: startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}

/** Lights the screen and slides away a lock that needs no proof. It shows nothing itself. */
class LightActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setShowWhenLocked(true); setTurnScreenOn(true)
        val lock = getSystemService(KeyguardManager::class.java)
        if (!lock.isKeyguardLocked) return done()
        lock.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = done()
            override fun onDismissCancelled() = done()
            override fun onDismissError() = done()
        })
        // Some phones never answer.
        Handler(Looper.getMainLooper()).postDelayed(::done, 2_500)
    }

    // Left up for a moment, because the screen only lights for something that is there.
    private fun done() { Handler(Looper.getMainLooper()).postDelayed({ lit?.complete(Unit); finish() }, 250) }

    companion object {
        private var lit: CompletableDeferred<Unit>? = null

        suspend fun light(c: Context) {
            val mine = CompletableDeferred<Unit>().also { lit = it }
            runCatching { c.startActivity(Intent(c, LightActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) }.onFailure { return }
            withTimeoutOrNull(4_000) { mine.await() }
        }
    }
}
