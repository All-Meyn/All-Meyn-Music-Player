package com.allmeyn.player.dsp

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One song's analysis, made ahead of playback (cpp/dsp/song_analysis.h) and remembered:
 * - [opening]: what the dynamics meter knows after the song's first 15 s of music, so restoring
 *   heads for the right amount from the song's first second;
 * - [clipsPerSecond]: clipped peaks found in the whole song (De-clipper Auto rebuilds them in songs
 *   at or above [AUTO_DECLIP_PER_SECOND]);
 * - [holdDb]: the level the true-peak limiter ends up holding over the whole song, for the settings
 *   and input gain summed up in [holdKey], so it can hold that from the start instead of stepping
 *   down mid-song (> 0 = not measured).
 * - [effects]: what the chain does to the song at fixed reference settings ([AutoProfile.REFERENCE],
 *   on a 40 s section; see [EFFECTS_SIZE]); [AutoProfile] corrects the sliders for them. Measured
 *   once per song: they don't depend on the sliders, the EQs, Volume or the output.
 *   [effectsKey] = [EFFECTS_VERSION] they were measured with.
 * - true resolution (pass 1; the Now playing "Quality" line, [resolutionLabel]): [bitsUsed] (16 / 24
 *   from the samples, 32 = finer), [cliffHz] (where the treble stops dead, 0 = nowhere), [fileBits]
 *   (16 / 24 / 32, 0 = lossy codec, -1 = DSD) and [rate]; [rate] 0 = not measured yet.
 * [size] / [modified] tell when the file changed. Pure: shared with the Windows app, unit-tested.
 */
data class SongAnalysis(
    val size: Long,
    val modified: Long,
    val seconds: Float,
    val clipsPerSecond: Float,
    val opening: FloatArray?,
    /** Linear gain before the chain the analysis assumed (ReplayGain). */
    val inputGain: Float,
    val holdKey: Int = 0,
    val holdDb: Float = 1f,
    val effectsKey: Int = 0,
    val effects: FloatArray? = null,
    val bitsUsed: Int = 0,
    val cliffHz: Float = 0f,
    val fileBits: Int = 0,
    val rate: Int = 0,
    /** The song's highest sample, dBFS (DSD as PCM can go over 0); for the DSD gain's clip guard. */
    val peakDb: Float = -200f,
) {
    /** Pass 1 measured the true resolution (analyses from before it are measured again once). */
    val hasResolution: Boolean get() = rate > 0

    val clipped: Boolean get() = clipsPerSecond >= AUTO_DECLIP_PER_SECOND
    val hasHold: Boolean get() = holdDb <= 0f

    /** The limiter level, if it was measured for exactly these [values] / [order] / [gain]. */
    fun holdFor(values: FloatArray, order: IntArray, gain: Float): Float? =
        if (hasHold && holdKey == holdKey(values, order, gain)) holdDb else null

    /** The measured effects, if measured the current way. */
    val currentEffects: FloatArray? get() = effects?.takeIf { effectsKey == EFFECTS_VERSION && it.size == EFFECTS_SIZE }

    fun toLine(key: String): String = listOf(
        key, size, modified, seconds, clipsPerSecond,
        opening?.joinToString(",") ?: "-", inputGain, holdKey, holdDb, effectsKey, effects?.joinToString(",") ?: "-",
        bitsUsed, cliffHz, fileBits, rate, peakDb,
    ).joinToString("\t")

    // FloatArray: compare by contents (data class equality is by reference for arrays).
    override fun equals(other: Any?): Boolean = other is SongAnalysis && size == other.size && modified == other.modified &&
        seconds == other.seconds && clipsPerSecond == other.clipsPerSecond && inputGain == other.inputGain &&
        holdKey == other.holdKey && holdDb == other.holdDb && effectsKey == other.effectsKey &&
        bitsUsed == other.bitsUsed && cliffHz == other.cliffHz && fileBits == other.fileBits && rate == other.rate && peakDb == other.peakDb &&
        (opening?.contentEquals(other.opening) ?: (other.opening == null)) && (effects?.contentEquals(other.effects) ?: (other.effects == null))
    override fun hashCode(): Int = listOf(size, modified, seconds, clipsPerSecond, inputGain, holdKey, holdDb, effectsKey).hashCode() * 31 +
        (opening?.contentHashCode() ?: 0) * 17 + (effects?.contentHashCode() ?: 0)

    companion object {
        /** Clipped peaks per second (per channel) from which De-clipper Auto rebuilds a song (native kAutoDeclipPerSecond). */
        const val AUTO_DECLIP_PER_SECOND = 1.0f
        /** Opening values: psrDb, meanDb, varDb, micro, macro. */
        const val OPENING_SIZE = 5
        /**
         * Effects (native SongEffects): cymbal emphasis (hi), tone change at 20-60 Hz (sub), 2.5-6 kHz
         * (presence), 12-20 kHz (top), loudness range change (lra), all dB; average restore amount.
         */
        const val EFFECTS_SIZE = 6
        const val E_HI = 0; const val E_SUB = 1; const val E_PRESENCE = 2; const val E_TOP = 3; const val E_LRA = 4; const val E_RESTORE = 5

        /**
         * How the effects are measured (reference settings, section): 2 = AutoProfile.REFERENCE on 40 s
         * from 25 % (whole song under 60 s). Older analyses (1 = at the sliders) are measured again.
         */
        const val EFFECTS_VERSION = 3  // 3: the dynamics rating retuned (2026-12-21)
        /** The section the effects are measured on: from this share of the song, this long (s). */
        const val SECTION_FROM = 0.25f
        const val SECTION_SECONDS = 40f

        /** Sums up what the limiter level depends on: the chain's values and order, and the gain before it. */
        fun holdKey(values: FloatArray, order: IntArray, gain: Float): Int =
            (values.contentHashCode() * 31 + order.contentHashCode()) * 31 + gain.toBits()

        /** A remembered line back ([key] to the analysis); null if it doesn't parse (an older line: measured again). */
        fun fromLine(line: String): Pair<String, SongAnalysis>? {
            val f = line.split('\t')
            if (f.size != 11 && f.size != 16) return null  // (11: from before the true resolution)
            return try {
                val opening = if (f[5] == "-") null else f[5].split(',').map { it.toFloat() }.toFloatArray()
                if (opening != null && opening.size != OPENING_SIZE) return null
                val effects = if (f[10] == "-") null else f[10].split(',').map { it.toFloat() }.toFloatArray()
                if (effects != null && effects.size != EFFECTS_SIZE) return null
                f[0] to SongAnalysis(
                    f[1].toLong(), f[2].toLong(), f[3].toFloat(), f[4].toFloat(), opening, f[6].toFloat(), f[7].toInt(), f[8].toFloat(),
                    f[9].toInt(), effects,
                    if (f.size == 16) f[11].toInt() else 0, if (f.size == 16) f[12].toFloat() else 0f,
                    if (f.size == 16) f[13].toInt() else 0, if (f.size == 16) f[14].toInt() else 0,
                    if (f.size == 16) f[15].toFloat() else -200f,
                )
            } catch (e: NumberFormatException) {
                null
            }
        }

        /** From NativeDsp.analysisMeasure's array. */
        fun fromMeasure(size: Long, modified: Long, m: FloatArray, inputGain: Float): SongAnalysis = SongAnalysis(
            size, modified, seconds = m[0], clipsPerSecond = m[1],
            opening = if (m[2] != 0f) m.copyOfRange(3, 3 + OPENING_SIZE) else null,
            inputGain = inputGain,
            bitsUsed = m.getOrElse(8) { 0f }.toInt(), cliffHz = m.getOrElse(9) { 0f },
            fileBits = m.getOrElse(10) { 0f }.toInt(), rate = m.getOrElse(11) { 0f }.toInt(),
            peakDb = m.getOrElse(12) { -200f },
        )
    }
}

/**
 * The Now playing "Quality" line: what the file really holds, from pass 1. Null when unknown, for
 * DSD and for lossy codecs (their Source line says what they are).
 * - A lossless file whose treble stops dead below 20.2 kHz: most likely made from an MP3 / AAC.
 * - Above 48 kHz with a cliff at 20-24.5 kHz: upsampled from a 44.1 / 48 kHz master.
 * - A 24 / 32-bit file whose samples never use the low 8 of 24 bits: 16-bit audio, padded.
 * - Otherwise: true, at its own bits and rate.
 */
fun resolutionLabel(a: SongAnalysis?): String? {
    if (a == null || !a.hasResolution || a.fileBits <= 0) return null
    val rate = if (a.rate % 1000 == 0) "${a.rate / 1000} kHz" else "%.1f kHz".format(a.rate / 1000f)
    val cliff = "%.1f kHz".format(a.cliffHz / 1000f)
    val lossy = a.cliffHz > 0f && a.cliffHz < LOSSY_CLIFF_HZ
    val upsampled = !lossy && a.rate > 48000 && a.cliffHz in LOSSY_CLIFF_HZ..UPSAMPLED_CLIFF_HZ
    val padded = a.fileBits >= 24 && a.bitsUsed <= 16
    val bits = if (padded) 16 else minOf(a.fileBits, a.bitsUsed.takeIf { it > 0 } ?: a.fileBits)
    return when {
        lossy -> "Likely from a lossy file (MP3 / AAC): treble stops at $cliff" + if (padded) ", 16-bit padded" else ""
        upsampled && padded -> "Upsampled CD audio: 16-bit, nothing above $cliff"
        upsampled -> "Upsampled from 44.1 / 48 kHz: nothing above $cliff ($bits-bit)"
        padded -> "16-bit audio padded to ${a.fileBits} bits ($rate)"
        else -> "True $bits-bit / $rate"
    }
}

/**
 * DSD played as PCM (no DAC DSD, or the engine on): DSD is mastered ~6 dB below PCM (SACD's 0 dB
 * is half the modulation), so it gets [DSD_GAIN_DB] when [wanted], less where the song's own peaks
 * (pass 1, before any gain) would then come within [DSD_PEAK_MARGIN_DB] of full scale: no limiter,
 * no clipping, the samples just scaled. 0 until the song is analysed, and for anything not DSD.
 */
fun dsdGainDb(wanted: Boolean, a: SongAnalysis?): Float {
    if (!wanted || a == null || !a.hasResolution || a.fileBits != -1) return 0f
    return minOf(DSD_GAIN_DB, -a.peakDb - DSD_PEAK_MARGIN_DB).coerceAtLeast(0f)
}

const val DSD_GAIN_DB = 6f
const val DSD_PEAK_MARGIN_DB = 1f

/** The DSD-to-PCM low-pass choices (Hz): 40 kHz at 176.4 kHz (default), 30 and 24 kHz at 88.2 kHz. */
val DSD_PCM_CUTOFFS = listOf(40000, 30000, 24000)

/** Below this, a cliff in a lossless file points to a lossy source (encoders low-pass at 11-20 kHz). */
const val LOSSY_CLIFF_HZ = 20200f

/** Up to this, a cliff in a >48 kHz file is a 44.1 / 48 kHz master's anti-alias filter. */
const val UPSAMPLED_CLIFF_HZ = 24500f

/**
 * Auto settings per song: the sliders' Dynamics, Impact, Presence and Air corrected for what the
 * engine measurably does to the song (SongAnalysis.effects, at [REFERENCE]). Tuned on the user's
 * songs (sweep of every setting per song, scored: more loudness range and punch; tone change over
 * 0.6 dB, cymbal emphasis over 1 dB, lost bass, limiting past -1 dB and width change cost): defaults
 * scored -0.44 in total, these rules +9.10, each song's own best +12.45; no song over 0.47 dB of
 * tone change. Pure, shared with the Windows app, unit-tested.
 */
object AutoProfile {
    /** Cymbal emphasis the rules aim for (dB). */
    const val TARGET_HI_DB = 0.8f

    /**
     * The most Dynamics auto settings give a song (%): even a song that has lost all its dynamics.
     * (The engine's dynamics rating, the restore amount, then scales it down for songs that kept some.)
     */
    const val MAX_DYNAMICS = 40f

    /**
     * The settings a song's effects are measured at, once: the engine's defaults (what the rules
     * were tuned at), without the EQs and Volume, so a song's measurement never goes out of date.
     */
    val REFERENCE = DspParams(enabled = true, eqOn = false, convOn = false, volumeDb = 0f, limiterOn = true, autoPerSong = false)
    // (The Standard dynamics rating: one measurement serves both. With Gentle a song is restored less
    // than measured, so its corrections err on the mild side.)

    /** [base] with [a]'s own Dynamics, Impact, Presence and Air; [base] itself until the song's effects are measured. */
    fun apply(base: DspParams, a: SongAnalysis): DspParams {
        val e = a.currentEffects ?: return base
        return base.copy(
            expansionPercent = dynamics(base.expansionPercent, e),
            impactPercent = impact(base.impactPercent, e),
            presencePercent = presence(base.presencePercent, e),
            airPercent = air(base.airPercent, e),
        )
    }

    /** "Dynamics 40 % · Impact 20 % · Presence 60 % · Air 0 %". */
    fun label(p: DspParams): String =
        "Dynamics ${p.expansionPercent.roundToInt()} % · Impact ${p.impactPercent.roundToInt()} % · " +
            "Presence ${p.presencePercent.roundToInt()} % · Air ${p.airPercent.roundToInt()} %"

    /** Expansion and Impact both sharpen cymbals: scaled to bring the emphasis to [TARGET_HI_DB]. */
    private fun hiScale(e: FloatArray) = (TARGET_HI_DB / max(e[SongAnalysis.E_HI], 0.05f)).coerceIn(0.35f, 1.3f)

    internal fun dynamics(base: Float, e: FloatArray): Float {
        if (base <= 0f) return base  // compression (or none) is left as set
        var d = (base * hiScale(e)).coerceIn(10f, MAX_DYNAMICS)
        // No loudness range gained in a song being restored (squashed / limited masters): gently.
        if (e[SongAnalysis.E_LRA] < 0.2f && e[SongAnalysis.E_RESTORE] > 0.5f) d = min(d, 20f)
        return d
    }

    internal fun impact(base: Float, e: FloatArray): Float {
        if (base <= 0f) return base
        var i = (base * hiScale(e)).coerceIn(10f, 45f)
        // Sub-bass lifted (Impact's low band on kicks): less Impact.
        val sub = e[SongAnalysis.E_SUB]
        if (sub > 0.4f) i = max(10f, i * 0.4f / sub)
        return i
    }

    /** The 2.5-6 kHz band raised: less Presence; lowered: more. */
    internal fun presence(base: Float, e: FloatArray): Float = (base - 60f * e[SongAnalysis.E_PRESENCE]).coerceIn(0f, 75f)

    /** The top octave lost (expansion pulls it down): a little more Air; gained: less. */
    internal fun air(base: Float, e: FloatArray): Float = (base - 10f * (e[SongAnalysis.E_TOP] + 0.2f)).coerceIn(0f, 15f)
}

/**
 * Brings one song's analysis up to date (both apps' scanners): pass 1 ([measure], with the gain in
 * dB the meter sees) when the file or its ReplayGain [gain] changed; the effects at
 * [AutoProfile.REFERENCE] on a section ([play] with from / length in seconds), once; and with
 * [wantHold] (the playing and next songs), the limiter level over the whole song for the settings
 * it will play with. Returns the new analysis, or null if nothing new was learned (also when
 * cancelled: [measure] / [play] return null).
 */
fun analyseSong(
    old: SongAnalysis?,
    size: Long,
    modified: Long,
    gain: Float,
    params: DspParams,
    wantHold: Boolean,
    measure: (gainDb: Float) -> FloatArray?,
    play: (values: FloatArray, order: IntArray, opening: FloatArray?, fromSeconds: Float, seconds: Float) -> FloatArray?,
): SongAnalysis? {
    val base = params.unheld
    var a = old?.takeIf { it.size == size && it.modified == modified && it.inputGain == gain }
    var learned = false
    if (a == null || !a.hasResolution) {
        val m = measure(20f * log10(gain) + (if (base.enabled) base.preGainDb else 0f)) ?: return null
        val fresh = SongAnalysis.fromMeasure(size, modified, m, gain)
        // (an analysis from before the true resolution keeps its effects and limiter level)
        a = a?.copy(bitsUsed = fresh.bitsUsed, cliffHz = fresh.cliffHz, fileBits = fresh.fileBits, rate = fresh.rate, peakDb = fresh.peakDb) ?: fresh
        learned = true
    }
    if (!base.processes) return a.takeIf { learned }  // (the true resolution is shown with the engine off too)
    if (base.autoPerSong && a.currentEffects == null) {
        val ref = AutoProfile.REFERENCE
        val section = a.seconds >= 60f
        // Started fresh (as tuned): the section's own dynamics, not the song's intro.
        val r = play(
            ref.toNativeValues(a.clipped), ref.toNativeOrder(), null,
            if (section) a.seconds * SongAnalysis.SECTION_FROM else 0f, if (section) SongAnalysis.SECTION_SECONDS else 0f,
        ) ?: return if (learned) a else null
        a = a.copy(effectsKey = SongAnalysis.EFFECTS_VERSION, effects = r.copyOfRange(1, 1 + SongAnalysis.EFFECTS_SIZE))
        learned = true
    }
    if (wantHold && base.limiterOn && !base.convActive) {  // (the convolution filter isn't part of the analysis)
        val played = if (base.autoPerSong) AutoProfile.apply(base, a) else base
        val values = played.toNativeValues(a.clipped)
        val order = played.toNativeOrder()
        if (a.holdFor(values, order, gain) == null) {
            val hold = play(values, order, a.opening, 0f, 0f)?.get(0)
            if (hold != null && hold <= 0f) {
                a = a.copy(holdKey = SongAnalysis.holdKey(values, order, gain), holdDb = hold)
                learned = true
            }
        }
    }
    return if (learned) a else null
}
