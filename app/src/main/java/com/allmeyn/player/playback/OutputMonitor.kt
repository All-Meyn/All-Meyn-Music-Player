package com.allmeyn.player.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.OutputEq
import com.allmeyn.player.dsp.OutputEngineStore
import com.allmeyn.player.dsp.OutputEqStore
import com.allmeyn.player.dsp.OutputId
import com.allmeyn.player.usb.UsbAudioDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import java.io.File

/**
 * Which output the music goes to (the USB driver's DAC, else what Android routes media to: a USB DAC,
 * Bluetooth, wired headphones, the speaker), and the headphone EQ that follows it (OutputEqStore,
 * filesDir/output_eqs.txt). App-scoped, main thread.
 *
 * Android doesn't say which output a stream uses before it plays, so this follows Android's usual
 * choice: USB, then Bluetooth, then wired, then the speaker.
 */
class OutputMonitor(private val context: Context, private val usbDriver: UsbAudioDriver) {
    val store = OutputEqStore(File(context.filesDir, "output_eqs.txt"))
    /** The Restoration Engine's settings per output (if switched on), and each output's usual volume. */
    val engines = OutputEngineStore(File(context.filesDir, "output_engines.txt"))

    private val _current = MutableStateFlow<OutputId?>(null)
    val current: StateFlow<OutputId?> = _current.asStateFlow()

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    // EQ changes are kept for the output in use.
    private val dspListener: (DspParams, DspParams) -> Unit = { old, new ->
        if (OutputEq.of(old) != OutputEq.of(new)) _current.value?.let { store.remember(it, new) }
        if (old.unheld != new.unheld) _current.value?.let { engines.remember(it, new) }
        if (old.boost != new.boost) _current.value?.let { engines.setBoost(it, new.boost) }
        // (after this change has reached every listener)
        if (old.lowVolumeOn != new.lowVolumeOn || (new.lowVolumeOn && new.lowVolumeDropDb == 0f && old.lowVolumeDropDb > 0f)) scope.launch { followVolume() }
    }

    // Low-volume listening follows the volume in use: Android's for music on this output, or the DAC's own.
    private var deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    private val volumeChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = followVolume()
    }

    /** The volume now, dB (at most 0 on Android's own outputs); null if there's none to read. */
    private fun volumeDb(): Float? {
        val driver = usbDriver.state.value
        if (driver.active) return driver.volume?.takeIf { !it.muted }?.db
        val step = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val db = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) audioManager.getStreamVolumeDb(AudioManager.STREAM_MUSIC, step, deviceType)
        else -45f * (1 - step.toFloat() / max)  // (about Android's usual curve)
        return if (db.isNaN()) null else db.coerceIn(-60f, 0f)
    }

    /** Whether there's a volume to follow (the screen says so if not). */
    fun volumeKnown(): Boolean = usbDriver.state.value.let { !it.active || it.volume != null }

    private fun followVolume() {
        val p = DspSettings.live
        val id = _current.value ?: return
        val db = if (p.lowVolumeOn) volumeDb() else null
        // The first time on an output, its volume now is taken as the usual one.
        val drop = if (db == null) 0f else ((engines.usualDb(id.key) ?: db.also { engines.setUsualDb(id, it) }) - db).coerceIn(0f, 40f)
        if (kotlin.math.abs(drop - p.lowVolumeDropDb) > 0.05f) DspSettings.update(context) { it.copy(lowVolumeDropDb = drop) }
    }

    /** "This is my usual volume" for the output in use. */
    fun setUsualVolume() {
        val id = _current.value ?: return
        engines.setUsualDb(id, volumeDb() ?: return)
        followVolume()
    }

    fun setEnginesPerOutput(on: Boolean) = engines.setEnabled(on, _current.value, DspSettings.live)

    fun start() {
        DspSettings.addListener(dspListener)
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        scope.launch {
            usbDriver.state.distinctUntilChangedBy { it.active to it.deviceName }.collect { refresh() }
        }
        scope.launch { usbDriver.state.distinctUntilChangedBy { it.volume }.collect { followVolume() } }
        ContextCompat.registerReceiver(context, volumeChanged, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }

    /** Remembering per output switched on/off (on: the output in use keeps the current EQ). */
    fun setEnabled(on: Boolean) {
        store.setEnabled(on)
        _current.value?.let { store.remember(it, DspSettings.live) }
    }

    private fun refresh() {
        val id = detect()
        if (id == _current.value) return
        _current.value = id
        DspSettings.update(context) { engines.switchTo(id, store.switchTo(id, it)) }
        followVolume()
    }

    private fun detect(): OutputId {
        val driver = usbDriver.state.value
        if (driver.active) return usb(driver.deviceName ?: usbDriver.findAudioDevice()?.productName)
        val outs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }?.let {
            deviceType = it.type
            // The USB device's own name, so the driver and Android's mixer share one EQ for a DAC.
            return usb(usbDriver.findAudioDevice()?.productName ?: it.productName?.toString())
        }
        val bt = mutableSetOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) bt += setOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER)
        outs.firstOrNull { it.type in bt }?.let {
            deviceType = it.type
            val name = it.productName?.toString()?.takeIf { n -> n.isNotBlank() } ?: "Bluetooth"
            return OutputId("bt:$name", "Bluetooth: $name")
        }
        outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }?.let {
            deviceType = it.type
            return OutputId("wired", "Wired headphones")
        }
        deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        return OutputId("speaker", "Phone speaker")
    }

    private fun usb(name: String?): OutputId {
        val n = name?.takeIf { it.isNotBlank() } ?: "USB DAC"
        return OutputId("usb:$n", "USB: $n")
    }
}
