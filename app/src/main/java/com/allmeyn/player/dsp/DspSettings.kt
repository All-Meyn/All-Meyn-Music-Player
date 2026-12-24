package com.allmeyn.player.dsp

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

/** Saved DSP settings (SharedPreferences "dsp"), readable from the playback thread. */
object DspSettings {
    private const val PREFS = "dsp"

    @Volatile var live: DspParams = DspParams()
        private set

    /** Bumped on every change, so the playback thread re-sends parameters only when needed. */
    @Volatile var version = 0
        private set

    /** Latest meters while the chain runs; null when it isn't running. */
    @Volatile var meters: DspMeters? = null

    private val listeners = CopyOnWriteArrayList<(old: DspParams, new: DspParams) -> Unit>()
    fun addListener(l: (old: DspParams, new: DspParams) -> Unit) = listeners.add(l)
    fun removeListener(l: (old: DspParams, new: DspParams) -> Unit) = listeners.remove(l)

    fun init(context: Context) {
        ConvolutionFiles.init(java.io.File(context.filesDir, "convolution"))
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = DspParams()
        live = DspParams(
            enabled = p.getBoolean("enabled", d.enabled),
            companderOn = p.getBoolean("companderOn", d.companderOn),
            expansionPercent = p.getFloat("expansionPercent", d.expansionPercent),
            transitionDb = p.getFloat("transitionOffsetDb", d.transitionDb),  // since 1.0.4: from the song's average (the old dBFS key is ignored)
            hfTransitionDb = p.getFloat("hfTransitionDb", d.hfTransitionDb),
            bassOn = p.getBoolean("bassOn", d.bassOn),
            bassPercent = p.getFloat("bassPercent", d.bassPercent),
            bassTransitionDb = p.getFloat("bassTransitionOffsetDb", d.bassTransitionDb),
            impactOn = p.getBoolean("impactOn", d.impactOn),
            impactPercent = p.getFloat("impactPercent", d.impactPercent),
            impactReleaseMs = p.getFloat("impactReleaseMs", d.impactReleaseMs),
            vocalOn = p.getBoolean("vocalOn", d.vocalOn),
            presencePercent = p.getFloat("presencePercent", d.presencePercent),
            detailPercent = p.getFloat("detailPercent", d.detailPercent),
            airPercent = p.getFloat("airPercent", d.airPercent),
            volumeDb = p.getFloat("volumeDb", d.volumeDb),
            preGainDb = p.getFloat("preGainDb", d.preGainDb),
            declipOn = p.getBoolean("declipOn", d.declipOn),
            declipAuto = p.getBoolean("declipAuto", d.declipAuto),
            autoPerSong = p.getBoolean("autoPerSong", d.autoPerSong),
            gentleRating = p.getBoolean("gentleRating", d.gentleRating),
            deepBassOn = p.getBoolean("deepBassOn", d.deepBassOn),
            deepBassPercent = p.getFloat("deepBassPercent", d.deepBassPercent),
            harshOn = p.getBoolean("harshOn", d.harshOn),
            harshPercent = p.getFloat("harshPercent", d.harshPercent),
            crossfeed = p.getInt("crossfeed", d.crossfeed),
            lowVolumeOn = p.getBoolean("lowVolumeOn", d.lowVolumeOn),
            lowVolumePercent = p.getFloat("lowVolumePercent", d.lowVolumePercent),
            limiterOn = p.getBoolean("limiterOn", d.limiterOn),  // replaced Soft Clip: on unless saved off
            eqOn = p.getBoolean("eqOn", d.eqOn),
            eq = p.getString("eqProfile", null)?.let { EqLibrary.decode(it).firstOrNull() } ?: d.eq,
            convOn = p.getBoolean("convOn", d.convOn),
            convGainDb = p.getFloat("convGainDb", d.convGainDb),
            conv = ConvolutionFilter(
                kind = ConvKind.entries.firstOrNull { it.name == p.getString("convKind", null) } ?: ConvKind.NONE,
                name = p.getString("convName", "").orEmpty(),
                irFile = p.getString("convFile", "").orEmpty(),
                graphic = p.getString("convGraphic", null)?.let { runCatching { GraphicEqParser.parse(it) }.getOrNull() }.orEmpty(),
                info = p.getString("convInfo", "").orEmpty(),
            ),
            order = p.getString("order", null)?.split(',')
                ?.mapNotNull { name -> DspProcessor.entries.firstOrNull { it.name == name } } ?: d.order,
        ).sanitized().let { loaded ->
            // Saved before the EQs had their own switch: keep what was heard (see fromSharedMaster).
            if (p.contains("enabled") && !p.contains(EQ_INDEPENDENT)) {
                loaded.fromSharedMaster().also { m ->
                    p.edit().putBoolean("eqOn", m.eqOn).putBoolean("convOn", m.convOn).putBoolean(EQ_INDEPENDENT, true).apply()
                }
            } else loaded
        }
        version++
    }

    fun update(context: Context, change: (DspParams) -> DspParams) {
        val old = live
        val new = change(old).sanitized()
        if (new == old) return
        live = new
        version++
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", new.enabled)
            .putBoolean(EQ_INDEPENDENT, true)
            .putBoolean("companderOn", new.companderOn)
            .putFloat("expansionPercent", new.expansionPercent)
            .putFloat("transitionOffsetDb", new.transitionDb)
            .putFloat("hfTransitionDb", new.hfTransitionDb)
            .putBoolean("bassOn", new.bassOn)
            .putFloat("bassPercent", new.bassPercent)
            .putFloat("bassTransitionOffsetDb", new.bassTransitionDb)
            .putBoolean("impactOn", new.impactOn)
            .putFloat("impactPercent", new.impactPercent)
            .putFloat("impactReleaseMs", new.impactReleaseMs)
            .putBoolean("vocalOn", new.vocalOn)
            .putFloat("presencePercent", new.presencePercent)
            .putFloat("detailPercent", new.detailPercent)
            .putFloat("airPercent", new.airPercent)
            .putFloat("volumeDb", new.volumeDb)
            .putFloat("preGainDb", new.preGainDb)
            .putBoolean("declipOn", new.declipOn)
            .putBoolean("declipAuto", new.declipAuto)
            .putBoolean("autoPerSong", new.autoPerSong)
            .putBoolean("gentleRating", new.gentleRating)
            .putBoolean("deepBassOn", new.deepBassOn)
            .putFloat("deepBassPercent", new.deepBassPercent)
            .putBoolean("harshOn", new.harshOn)
            .putFloat("harshPercent", new.harshPercent)
            .putInt("crossfeed", new.crossfeed)
            .putBoolean("lowVolumeOn", new.lowVolumeOn)
            .putFloat("lowVolumePercent", new.lowVolumePercent)
            .putBoolean("limiterOn", new.limiterOn)
            .putString("order", new.order.joinToString(",") { it.name })
            .putBoolean("eqOn", new.eqOn)
            .putString("eqProfile", EqLibrary.encode(listOf(new.eq)))
            .putBoolean("convOn", new.convOn)
            .putFloat("convGainDb", new.convGainDb)
            .putString("convKind", new.conv.kind.name)
            .putString("convName", new.conv.name)
            .putString("convFile", new.conv.irFile)
            .putString("convGraphic", if (new.conv.graphic.isEmpty()) "" else GraphicEqParser.toText(new.conv.graphic))
            .putString("convInfo", new.conv.info)
            .apply()
        listeners.forEach { it(old, new) }
    }
}
