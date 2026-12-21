package com.allmeyn.desktop.engine

import com.allmeyn.player.dsp.DSD_PCM_CUTOFFS
import java.util.prefs.Preferences

/**
 * DSD played as PCM, as on Android (decode/DsdPcm.kt): the low-pass ([cutoffHz]: 40 kHz at 176.4 kHz,
 * or 30 / 24 kHz at 88.2 kHz) and the +6 dB to PCM's level ([gain]; per song, less where its peaks
 * would clip: the song's seed carries it). Native DSD and DoP are never touched.
 */
object DsdPcmSetting {
    private val prefs: Preferences = Preferences.userRoot().node("com/allmeyn/desktop")

    @Volatile var cutoffHz: Int = prefs.getInt("dsdCutoffHz", DSD_PCM_CUTOFFS[0]).takeIf { it in DSD_PCM_CUTOFFS } ?: DSD_PCM_CUTOFFS[0]
        private set
    @Volatile var gain: Boolean = prefs.getBoolean("dsdGain", false)
        private set

    /** Hands the low-pass to the engine (at start and after a change). */
    fun apply() {
        if (NativeEngine.isReady) NativeEngine.setDsdPcmCutoff(cutoffHz)
    }

    fun setCutoffHz(hz: Int) {
        cutoffHz = hz
        prefs.putInt("dsdCutoffHz", hz)
        apply()
    }

    fun setGain(on: Boolean) {
        gain = on
        prefs.putBoolean("dsdGain", on)
    }
}
