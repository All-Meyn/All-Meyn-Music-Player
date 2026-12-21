package com.allmeyn.player.playback

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothCodecStatus
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Parcelable
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Bluetooth (A2DP) codec in use: [type] as BluetoothCodecConfig's SOURCE_CODEC_TYPE_*, [sampleRate]
 * and [bitsPerSample] as its bit flags, [specific1] its codec-specific value (LDAC: the quality mode).
 */
data class BtCodec(val type: Int, val sampleRate: Int, val bitsPerSample: Int, val specific1: Long) {

    /** E.g. "LDAC 990 kbps · 96 kHz / 24-bit". */
    val label: String get() {
        val hz = rateHz(sampleRate)
        val bits = when {
            bitsPerSample and 0x4 != 0 -> 32
            bitsPerSample and 0x2 != 0 -> 24
            bitsPerSample and 0x1 != 0 -> 16
            else -> 0
        }
        val format = listOfNotNull(
            hz?.let { if (it % 1000 == 0) "${it / 1000} kHz" else "%.1f kHz".format(it / 1000f) },
            bits.takeIf { it > 0 }?.let { "$it-bit" },
        ).joinToString(" / ")
        return listOf("${name(type)} ${bitrate(type, hz, specific1)}".trim(), format).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    companion object {
        // BluetoothCodecConfig.SOURCE_CODEC_TYPE_* and SAMPLE_RATE_* (the same values on every Android version).
        const val SBC = 0
        const val AAC = 1
        const val APTX = 2
        const val APTX_HD = 3
        const val LDAC = 4
        const val LC3 = 5
        const val OPUS = 6

        fun name(type: Int) = when (type) {
            SBC -> "SBC"
            AAC -> "AAC"
            APTX -> "aptX"
            APTX_HD -> "aptX HD"
            LDAC -> "LDAC"
            LC3 -> "LC3"
            OPUS -> "Opus"
            else -> "Codec $type"
        }

        fun rateHz(flags: Int): Int? = when {
            flags and 0x20 != 0 -> 192_000
            flags and 0x10 != 0 -> 176_400
            flags and 0x08 != 0 -> 96_000
            flags and 0x04 != 0 -> 88_200
            flags and 0x02 != 0 -> 48_000
            flags and 0x01 != 0 -> 44_100
            else -> null
        }

        /**
         * The bit rate: exact for aptX / aptX HD (fixed 4:1 of 16 / 24-bit stereo) and LDAC (its quality
         * mode: 990 / 660 / 330 kbps, 909 / 606 / 303 at 44.1 / 88.2 kHz); Android's usual rate for SBC
         * (bitpool 53) and AAC (its encoder's 320 kbps ceiling); "adaptive" where it varies.
         */
        fun bitrate(type: Int, hz: Int?, specific1: Long): String {
            val family441 = hz == 44_100 || hz == 88_200 || hz == 176_400
            return when (type) {
                SBC -> if (hz == 48_000) "~345 kbps" else "~328 kbps"
                AAC -> "≤ 320 kbps"
                APTX -> if (hz == 48_000) "384 kbps" else "352 kbps"
                APTX_HD -> if (hz == 48_000) "576 kbps" else "529 kbps"
                LDAC -> when (specific1) {
                    1000L -> if (family441) "909 kbps" else "990 kbps"
                    1001L -> if (family441) "606 kbps" else "660 kbps"
                    1002L -> if (family441) "303 kbps" else "330 kbps"
                    else -> "adaptive (up to ${if (family441) 909 else 990} kbps)"
                }
                LC3, OPUS -> "variable"
                else -> ""
            }
        }

        /** From a BluetoothCodecStatus (public from Android 13; the same hidden class before). */
        fun from(status: Any?): BtCodec? = try {
            if (status == null) null
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && status is BluetoothCodecStatus) {
                status.codecConfig?.let { BtCodec(it.codecType, it.sampleRate, it.bitsPerSample, it.codecSpecific1) }
            } else {
                val config = status.javaClass.getMethod("getCodecConfig").invoke(status)
                config?.let { c ->
                    fun get(name: String) = c.javaClass.getMethod(name).invoke(c)
                    BtCodec(get("getCodecType") as Int, get("getSampleRate") as Int, get("getBitsPerSample") as Int, get("getCodecSpecific1") as Long)
                }
            }
        } catch (e: Exception) {
            Log.w("BtCodec", "codec status: ${e.message}")
            null
        }
    }
}

/**
 * The Bluetooth codec Android uses, from its "codec config changed" broadcast (sent when a headset
 * connects or the codec changes; needs BLUETOOTH_CONNECT, "Nearby devices", from Android 12).
 * Reading it on demand (BluetoothA2dp.getCodecStatus) is for system apps from Android 13; it's tried
 * once at start and after the permission is granted, for older versions. App-scoped, main thread.
 */
class BluetoothCodecMonitor(private val context: Context) {
    private val _codec = MutableStateFlow<BtCodec?>(null)
    val codec: StateFlow<BtCodec?> = _codec.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                ACTION_CODEC_CONFIG_CHANGED -> {
                    @Suppress("DEPRECATION")
                    val status: Parcelable? = intent.getParcelableExtra(EXTRA_CODEC_STATUS)
                    BtCodec.from(status)?.let { _codec.value = it }
                }
                ACTION_CONNECTION_STATE_CHANGED ->
                    if (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED) _codec.value = null
            }
        }
    }

    fun start() {
        val filter = IntentFilter().apply {
            addAction(ACTION_CODEC_CONFIG_CHANGED)
            addAction(ACTION_CONNECTION_STATE_CHANGED)
        }
        // Sent by the Bluetooth app (another package): exported.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
        readNow()
    }

    /** True if Android lets the app see the codec (Nearby devices from Android 12). */
    fun permitted(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Asks Android for the current codec (older versions only answer an ordinary app). */
    @SuppressLint("MissingPermission")  // permitted() checks BLUETOOTH_CONNECT first
    fun readNow() {
        if (!permitted() || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        val adapter: BluetoothAdapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        try {
            adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    try {
                        val device: BluetoothDevice? = proxy.connectedDevices.firstOrNull()
                        if (device != null) {
                            val status = proxy.javaClass.getMethod("getCodecStatus", BluetoothDevice::class.java).invoke(proxy, device)
                            BtCodec.from(status)?.let { _codec.value = it }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "getCodecStatus: ${e.message}")
                    } finally {
                        adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy)
                    }
                }
                override fun onServiceDisconnected(profile: Int) {}
            }, BluetoothProfile.A2DP)
        } catch (e: SecurityException) {
            Log.w(TAG, "A2DP proxy: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "BluetoothCodec"
        const val ACTION_CODEC_CONFIG_CHANGED = "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
        const val ACTION_CONNECTION_STATE_CHANGED = "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED"
        const val EXTRA_CODEC_STATUS = "android.bluetooth.extra.CODEC_STATUS"
    }
}
