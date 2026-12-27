package app.bodi

import android.Manifest
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * The microphone in wireless earbuds. Android only opens it the way it does for a phone call, so sound is a little
 * plainer while it is open, and music can't play at the same time. Call from the main thread.
 */
class Earbuds(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var wanted = false
    private var turn = 0
    /** Bodi has told Android it is in a call, because the earbuds would not open without that. */
    @Volatile var acting = false; private set

    /** Earbuds or a headset that can be spoken into are connected. */
    val there get() = microphone() != null

    /** Their microphone is open. */
    @Volatile var linked = false; private set

    @Suppress("DEPRECATION") // The replacement came with Android 12.
    private fun microphone(): AudioDeviceInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 31) audio.availableCommunicationDevices.firstOrNull { it.type in SPOKEN_INTO }
        else audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type in SPOKEN_INTO }
    }.getOrNull()

    /** Opens it, and calls [then] once it is open or has failed to be. With [firmly] it also tries the surer way, which other apps can notice. */
    fun link(firmly: Boolean, then: (Boolean) -> Unit) {
        val mine = ++turn; wanted = true
        if (!ask()) { wanted = false; linked = false; return then(false) }
        val began = SystemClock.uptimeMillis()
        fun look() {
            if (mine != turn) return
            val waited = SystemClock.uptimeMillis() - began
            linked = isOpen()
            when {
                linked -> then(true)
                firmly && !acting && waited > FIRM_MS -> { acting = true; runCatching { audio.mode = AudioManager.MODE_IN_COMMUNICATION }; ask(); main.postDelayed(::look, 100) }
                waited > GIVE_UP_MS -> { Diary.note("the earbuds' microphone didn't open"); unlink(); then(false) }
                else -> main.postDelayed(::look, 80)
            }
        }
        look()
    }

    @Suppress("DEPRECATION")
    private fun ask(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 31) audio.setCommunicationDevice(microphone() ?: return false)
        else { if (!there || !audio.isBluetoothScoAvailableOffCall) return false; audio.startBluetoothSco(); audio.isBluetoothScoOn = true; true }
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun isOpen() = runCatching { if (Build.VERSION.SDK_INT >= 31) audio.communicationDevice?.type in SPOKEN_INTO else audio.isBluetoothScoOn }.getOrDefault(false)

    /** Whether it still is. They may have been put back in their case. */
    fun check(): Boolean { if (linked && (!there || !isOpen())) unlink(); return linked }

    @Suppress("DEPRECATION")
    fun unlink() {
        turn++; linked = false
        if (!wanted && !acting) return
        wanted = false
        runCatching { if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice() else { audio.isBluetoothScoOn = false; audio.stopBluetoothSco() } }
        if (acting) { acting = false; runCatching { audio.mode = AudioManager.MODE_NORMAL } }
    }

    /** What plays now is heard by the owner alone. A Bluetooth loudspeaker or a car must never read their messages out. */
    fun private(): Boolean = look().also { alone = it; lookedAt = SystemClock.uptimeMillis() }
    /** The same, at most two seconds old, for asking many times a second. Not for deciding what to read out. */
    fun privateLately() = if (SystemClock.uptimeMillis() - lookedAt > 2_000) private() else alone
    @Volatile private var alone = false
    @Volatile private var lookedAt = -10_000L

    private fun look(): Boolean {
        val outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        if (outs.any { it.type in WORN }) return true
        val wireless = outs.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }.map { it.productName?.toString() }
        if (wireless.isEmpty() || !mayAsk()) return false
        val worn = runCatching { @Suppress("MissingPermission") context.getSystemService(BluetoothManager::class.java).adapter.bondedDevices.filter { it.bluetoothClass?.deviceClass in HEADPHONES }.map { it.name } }.getOrDefault(emptyList())
        return wireless.all { it in worn }
    }
    private fun mayAsk() = Build.VERSION.SDK_INT < 31 || context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val FIRM_MS = 2_500L
        const val GIVE_UP_MS = 5_000L
        val SPOKEN_INTO = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
        val WORN = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
        val HEADPHONES = setOf(BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES, BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET)
    }
}
