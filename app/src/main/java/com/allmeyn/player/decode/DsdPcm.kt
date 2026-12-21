package com.allmeyn.player.decode

import android.content.Context
import android.content.SharedPreferences
import com.allmeyn.player.dsp.DSD_PCM_CUTOFFS

/**
 * DSD played as PCM (a DAC without DSD, the phone's own output, or with the Restoration Engine or
 * an EQ on): the low-pass that removes DSD's ultrasonic noise ([cutoffHz]: 40 kHz at 176.4 kHz, or
 * 30 / 24 kHz at 88.2 kHz) and the +6 dB that brings DSD up to PCM's level ([gain]; per song, less
 * where its peaks would clip: dsdGainDb). Native DSD and DoP to the DAC are never touched.
 */
object DsdPcm {
    const val KEY_CUTOFF = "cutoffHz"
    const val KEY_GAIN = "gain"

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("dsd_pcm", Context.MODE_PRIVATE)

    fun cutoffHz(context: Context): Int = prefs(context).getInt(KEY_CUTOFF, DSD_PCM_CUTOFFS[0]).takeIf { it in DSD_PCM_CUTOFFS } ?: DSD_PCM_CUTOFFS[0]

    fun gain(context: Context): Boolean = prefs(context).getBoolean(KEY_GAIN, false)

    fun setCutoffHz(context: Context, hz: Int) = prefs(context).edit().putInt(KEY_CUTOFF, hz).apply()

    fun setGain(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY_GAIN, on).apply()
}
