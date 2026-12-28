package com.allmeyn.player.dsp

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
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
 * - [loudnessLufs]: integrated loudness (BS.1770, gated, of the file itself): ReplayGain for files
 *   without tags ([MeasuredGain]); [NOT_MEASURED] in analyses from before it (pass 1 runs again once).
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
    val loudnessLufs: Float = NOT_MEASURED,
) {
    /** Pass 1 measured the loudness (-200 = silent). */
    val hasLoudness: Boolean get() = loudnessLufs != NOT_MEASURED

    /** Pass 1 measured the true resolution (analyses from before it are measured again once). */
    val hasResolution: Boolean get() = rate > 0

    val clipped: Boolean get() = clipsPerSecond >= AUTO_DECLIP_PER_SECOND
    val hasHold: Boolean get() = holdDb <= 0f

    /** The limiter level, if it was measured for exactly these [values] / [order] / [gain]. */
    fun holdFor(values: FloatArray, order: IntArray, gain: Float): Float? =
        if (hasHold && holdKey == holdKey(values, order, gain)) holdDb else null

    /** The measured effects, if measured the current way. */
    val currentEffects: FloatArray? get() = effects?.takeIf {
        // (3: without Bass Restoration, 4: without the level and the hits; used until the song is
        // measured again, what they don't cover then plays as set)
        effectsKey == EFFECTS_VERSION && it.size == EFFECTS_SIZE ||
            effectsKey == 4 && it.size == EFFECTS_SIZE_4 || effectsKey == 3 && it.size == EFFECTS_SIZE_3
    }

    /** The effects were never measured, or an older way: measured (again) when it's the song's turn. */
    val needsEffects: Boolean get() = currentEffects == null || effectsKey != EFFECTS_VERSION

    fun toLine(key: String): String = listOf(
        key, size, modified, seconds, clipsPerSecond,
        opening?.joinToString(",") ?: "-", inputGain, holdKey, holdDb, effectsKey, effects?.joinToString(",") ?: "-",
        bitsUsed, cliffHz, fileBits, rate, peakDb, loudnessLufs,
    ).joinToString("\t")

    // FloatArray: compare by contents (data class equality is by reference for arrays).
    override fun equals(other: Any?): Boolean = other is SongAnalysis && size == other.size && modified == other.modified &&
        seconds == other.seconds && clipsPerSecond == other.clipsPerSecond && inputGain == other.inputGain &&
        holdKey == other.holdKey && holdDb == other.holdDb && effectsKey == other.effectsKey &&
        bitsUsed == other.bitsUsed && cliffHz == other.cliffHz && fileBits == other.fileBits && rate == other.rate && peakDb == other.peakDb && loudnessLufs == other.loudnessLufs &&
        (opening?.contentEquals(other.opening) ?: (other.opening == null)) && (effects?.contentEquals(other.effects) ?: (other.effects == null))
    override fun hashCode(): Int = listOf(size, modified, seconds, clipsPerSecond, inputGain, holdKey, holdDb, effectsKey).hashCode() * 31 +
        (opening?.contentHashCode() ?: 0) * 17 + (effects?.contentHashCode() ?: 0)

    companion object {
        /** Whether the library's analysis still has something to measure for a song ([a] = what's remembered). */
        fun workLeft(a: SongAnalysis?, p: DspParams): Boolean =
            a == null || !a.hasResolution || !a.hasLoudness || (p.unheld.processes && p.autoPerSong && a.needsEffects)

        /** Clipped peaks per second (per channel) from which De-clipper Auto rebuilds a song (native kAutoDeclipPerSecond). */
        const val AUTO_DECLIP_PER_SECOND = 1.0f
        /** [loudnessLufs] of an analysis from before it was measured. */
        const val NOT_MEASURED = 99f
        /** Opening values: psrDb, meanDb, varDb, micro, macro. */
        const val OPENING_SIZE = 5
        /**
         * Effects (native SongEffects): cymbal emphasis (hi), tone change at 20-60 Hz (sub), 2.5-6 kHz
         * (presence), 12-20 kHz (top), loudness range change (lra), all dB; average restore amount;
         * tone change at 60-150 Hz from Bass Restoration alone at 50 % (bass body), dB; the song's level
         * change at its own auto settings, Pre-gain aside (level), dB; the usual time between its hits
         * (hit gap), ms, 0 = hardly any.
         */
        const val EFFECTS_SIZE = 9
        const val EFFECTS_SIZE_4 = 7
        const val EFFECTS_SIZE_3 = 6
        const val E_HI = 0; const val E_SUB = 1; const val E_PRESENCE = 2; const val E_TOP = 3; const val E_LRA = 4; const val E_RESTORE = 5; const val E_BASS_BODY = 6
        const val E_LEVEL = 7; const val E_HIT_GAP = 8

        /**
         * How the effects are measured (reference settings, section): 2 = AutoProfile.REFERENCE on 40 s
         * from 25 % (whole song under 60 s). Older analyses (1 = at the sliders) are measured again.
         */
        const val EFFECTS_VERSION = 5  // 3: the dynamics rating retuned (2026-12-21); 4: + Bass Restoration; 5: + level, hit gap
        /** The section the effects are measured on: from this share of the song, this long (s). */
        const val SECTION_FROM = 0.25f
        const val SECTION_SECONDS = 40f

        /** Sums up what the limiter level depends on: the chain's values and order, and the gain before it. */
        fun holdKey(values: FloatArray, order: IntArray, gain: Float): Int =
            (values.contentHashCode() * 31 + order.contentHashCode()) * 31 + gain.toBits()

        /** A remembered line back ([key] to the analysis); null if it doesn't parse (an older line: measured again). */
        fun fromLine(line: String): Pair<String, SongAnalysis>? {
            val f = line.split('\t')
            if (f.size != 11 && f.size != 16 && f.size != 17) return null  // (11: before the true resolution; 16: before loudness)
            return try {
                val opening = if (f[5] == "-") null else f[5].split(',').map { it.toFloat() }.toFloatArray()
                if (opening != null && opening.size != OPENING_SIZE) return null
                val effects = if (f[10] == "-") null else f[10].split(',').map { it.toFloat() }.toFloatArray()
                if (effects != null && effects.size != EFFECTS_SIZE && effects.size != EFFECTS_SIZE_4 && effects.size != EFFECTS_SIZE_3) return null
                f[0] to SongAnalysis(
                    f[1].toLong(), f[2].toLong(), f[3].toFloat(), f[4].toFloat(), opening, f[6].toFloat(), f[7].toInt(), f[8].toFloat(),
                    f[9].toInt(), effects,
                    if (f.size >= 16) f[11].toInt() else 0, if (f.size >= 16) f[12].toFloat() else 0f,
                    if (f.size >= 16) f[13].toInt() else 0, if (f.size >= 16) f[14].toInt() else 0,
                    if (f.size >= 16) f[15].toFloat() else -200f,
                    if (f.size == 17) f[16].toFloat() else NOT_MEASURED,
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
            loudnessLufs = m.getOrElse(13) { NOT_MEASURED },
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
 * Auto settings per song: the sliders' Dynamics, Impact, Bass, Presence, Air, Transitions and Release corrected for what the
 * engine measurably does to the song (SongAnalysis.effects, at [REFERENCE]). Tuned on the user's
 * songs (sweep of every setting per song, scored: more loudness range and punch; tone change over
 * 0.6 dB, cymbal emphasis over 1 dB, lost bass, limiting past -1 dB and width change cost): defaults
 * scored -0.44 in total, these rules +9.10, each song's own best +12.45; no song over 0.47 dB of
 * tone change. Bass Restoration was added later, tuned on six more songs (2026-12-22). Pure, shared with the Windows app, unit-tested.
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
     * Bass Restoration trims the bass body (60-150 Hz) between hits: 0.07-0.35 dB at 50 % on the user's
     * songs. Its amount is scaled to cost each song the same: the slider's own value for a song
     * that loses this much at 50 % (their average), about 0.1 dB at the default 25 %.
     */
    const val BASS_BODY_DB = 0.18f
    const val MIN_BASS = 5f
    const val MAX_BASS = 60f

    /** Songs restored less than this (already dynamic) play without Bass Restoration. */
    const val BASS_MIN_RESTORE = 0.3f

    /**
     * Transition's limits, dB. At +3 a song that needs little restoring (A Case Of You) lost 0.3 dB of
     * loudness range to come out 0.4 dB quieter; the user's other songs need -0.6 to +0.2.
     */
    const val MAX_TRANSITION_DB = 1.5f
    const val MIN_TRANSITION_DB = -1f

    /** Bass Transition: the most it may give the bass back, dB. */
    const val MIN_BASS_TRANSITION_DB = -6f

    /**
     * Impact's Release, as a share of the time between a song's hits, at the default 200 ms: let go
     * well before the next hit. 50-135 ms on the user's songs, which scored better than 200 ms.
     */
    const val RELEASE_SHARE = 0.2f

    /**
     * The settings a song's effects are measured at, once: the engine's defaults (what the rules
     * were tuned at), without the EQs and Volume, so a song's measurement never goes out of date.
     */
    val REFERENCE = DspParams(enabled = true, eqOn = false, convOn = false, volumeDb = 0f, limiterOn = true, autoPerSong = false)
    // (The Standard dynamics rating: one measurement serves both. With Gentle a song is restored less
    // than measured, so its corrections err on the mild side.)

    /** [base] with [a]'s own Dynamics, Impact, Bass, Presence, Air, Transitions and Release; [base] itself until the song's effects are measured. */
    fun apply(base: DspParams, a: SongAnalysis): DspParams = a.currentEffects?.let { apply(base, it) } ?: base

    /** [base] corrected for a song's measured effects [e] (SongAnalysis.currentEffects). */
    fun apply(base: DspParams, e: FloatArray): DspParams = base.copy(
        expansionPercent = dynamics(base.expansionPercent, e),
        impactPercent = impact(base.impactPercent, e),
        presencePercent = presence(base.presencePercent, e),
        airPercent = air(base.airPercent, e),
        // Auto switches Bass Restoration on and off itself (an Amount of 0 keeps it off).
        bassOn = if (decidesBass(e)) wantsBass(e) && base.bassPercent > 0f else base.bassOn,
        bassPercent = if (wantsBass(e)) bass(base.bassPercent, e) else base.bassPercent,
        transitionDb = transition(base.transitionDb, base.expansionPercent, e),
        bassTransitionDb = bassTransition(base.bassTransitionDb, e),
        impactReleaseMs = release(base.impactReleaseMs, e),
    )

    /** The song's effects cover Bass Restoration (not in analyses from before it): auto decides, not its switch. */
    fun decidesBass(e: FloatArray?): Boolean = e != null && e.size > SongAnalysis.E_BASS_BODY

    /** The song has lost dynamics, so auto uses Bass Restoration on it. */
    fun wantsBass(e: FloatArray?): Boolean = e != null && decidesBass(e) && e[SongAnalysis.E_RESTORE] >= BASS_MIN_RESTORE

    // ---- Dragging a slider under auto settings per song -------------------------------------------
    // The sliders show the song's own values. Dragging one to [v] changes the setting every song
    // starts from so that this song (effects [e]) gets [v], as far as the rules allow; other songs
    // move with it. Past this song's limit nothing more changes (the other songs would drift unseen).
    // [e] null (auto off, or the song isn't analysed): the setting itself.

    fun setDynamics(p: DspParams, v: Float, e: FloatArray?): DspParams {
        if (e == null || v <= 0f) return p.copy(expansionPercent = v)  // (compression isn't corrected)
        val base = (v.coerceIn(10f, MAX_DYNAMICS) / hiScale(e)).coerceIn(0f, 50f)
        return if (same(dynamics(base, e), dynamics(p.expansionPercent, e))) p else p.copy(expansionPercent = base)
    }

    fun setImpact(p: DspParams, v: Float, e: FloatArray?): DspParams {
        if (e == null || v <= 0f) return p.copy(impactPercent = v)
        val base = ((v / subScale(e)).coerceIn(10f, 45f) / hiScale(e)).coerceIn(0f, 100f)
        return if (same(impact(base, e), impact(p.impactPercent, e))) p else p.copy(impactPercent = base)
    }

    fun setPresence(p: DspParams, v: Float, e: FloatArray?): DspParams {
        if (e == null) return p.copy(presencePercent = v)
        val base = (v.coerceIn(0f, 75f) + 60f * e[SongAnalysis.E_PRESENCE]).coerceIn(0f, 100f)
        return if (same(presence(base, e), presence(p.presencePercent, e))) p else p.copy(presencePercent = base)
    }

    fun setAir(p: DspParams, v: Float, e: FloatArray?): DspParams {
        if (e == null) return p.copy(airPercent = v)
        val base = (v.coerceIn(0f, 15f) + 10f * (e[SongAnalysis.E_TOP] + 0.2f)).coerceIn(0f, 100f)
        return if (same(air(base, e), air(p.airPercent, e))) p else p.copy(airPercent = base)
    }

    fun setBass(p: DspParams, v: Float, e: FloatArray?): DspParams {
        if (e == null || !wantsBass(e) || v <= 0f) return p.copy(bassPercent = v)
        val base = (v.coerceIn(MIN_BASS, MAX_BASS) / bassScale(e)).coerceIn(0f, 100f)
        return if (same(bass(base, e), bass(p.bassPercent, e))) p else p.copy(bassPercent = base)
    }

    fun setTransition(p: DspParams, v: Float, e: FloatArray?): DspParams {
        if (e == null) return p.copy(transitionDb = v)
        val base = (v - transitionOffset(p.expansionPercent, e)).coerceIn(-12f, 12f)
        return if (same(transition(base, p.expansionPercent, e), transition(p.transitionDb, p.expansionPercent, e))) p else p.copy(transitionDb = base)
    }

    fun setBassTransition(p: DspParams, v: Float, e: FloatArray?): DspParams {
        if (e == null) return p.copy(bassTransitionDb = v)
        val base = (v - bassOffset(e)).coerceIn(-12f, 12f)
        return if (same(bassTransition(base, e), bassTransition(p.bassTransitionDb, e))) p else p.copy(bassTransitionDb = base)
    }

    fun setRelease(p: DspParams, v: Float, e: FloatArray?): DspParams {
        if (e == null) return p.copy(impactReleaseMs = v)
        val base = (v / releaseScale(e)).coerceIn(25f, 1500f)
        return if (same(release(base, e), release(p.impactReleaseMs, e))) p else p.copy(impactReleaseMs = base)
    }

    private fun same(a: Float, b: Float) = abs(a - b) < 0.01f

    /** "Dynamics 40 % · Impact 20 % · Bass 25 % · Presence 60 % · Air 0 %" ("Bass off"). */
    fun label(p: DspParams): String =
        "Dynamics ${p.expansionPercent.roundToInt()} % · Impact ${p.impactPercent.roundToInt()} % · " +
            (if (p.bassOn) "Bass ${p.bassPercent.roundToInt()} % · " else "Bass off · ") +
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
        val k = subScale(e)
        if (k < 1f) i = max(10f, i * k)
        return i
    }

    /** Sub-bass lifted (Impact's low band on kicks): less Impact. */
    private fun subScale(e: FloatArray): Float = e[SongAnalysis.E_SUB].let { if (it > 0.4f) 0.4f / it else 1f }

    /** The more bass body it costs the song, the less Bass Restoration. */
    internal fun bass(base: Float, e: FloatArray): Float = if (base <= 0f) base else (base * bassScale(e)).coerceIn(MIN_BASS, MAX_BASS)

    private fun bassScale(e: FloatArray): Float = (BASS_BODY_DB / max(-e[SongAnalysis.E_BASS_BODY], 0.01f)).coerceIn(0.5f, 2f)

    /** The song as loud with the engine as without (Pre-gain aside). */
    internal fun transition(base: Float, dynamics: Float, e: FloatArray): Float = (base + transitionOffset(dynamics, e)).coerceIn(-12f, 12f)

    /**
     * Transition is a level: it turns the song down by itself x Dynamics x the restore amount. So
     * what undoes the measured level change is that divided by the Dynamics it was measured at (the
     * song's own from the default) and the restore amount. Compression is left as set.
     */
    private fun transitionOffset(base: Float, e: FloatArray): Float {
        if (base <= 0f || e.size <= SongAnalysis.E_LEVEL) return 0f
        val strength = dynamics(REFERENCE.expansionPercent, e) / 100f * e[SongAnalysis.E_RESTORE]
        if (strength < 0.01f) return 0f  // (already dynamic: Transition does nothing to it)
        return (e[SongAnalysis.E_LEVEL] / strength).coerceIn(MIN_TRANSITION_DB, MAX_TRANSITION_DB)
    }

    /** The bass body Bass Restoration trims, given back. */
    internal fun bassTransition(base: Float, e: FloatArray): Float = (base + bassOffset(e)).coerceIn(-12f, 12f)

    // (Its loss at 50 %, where its strength is 0.25 x the restore amount; both go with the Amount.)
    private fun bassOffset(e: FloatArray): Float =
        if (!wantsBass(e) || e.size <= SongAnalysis.E_LEVEL) 0f
        else (e[SongAnalysis.E_BASS_BODY] / (0.25f * e[SongAnalysis.E_RESTORE])).coerceIn(MIN_BASS_TRANSITION_DB, 0f)

    /** Impact lets go in time for the song's next hit. */
    internal fun release(base: Float, e: FloatArray): Float = (base * releaseScale(e)).coerceIn(25f, 1500f)

    private fun releaseScale(e: FloatArray): Float {
        val gap = if (e.size > SongAnalysis.E_HIT_GAP) e[SongAnalysis.E_HIT_GAP] else 0f
        return if (gap <= 0f) 1f else (gap * RELEASE_SHARE / REFERENCE.impactReleaseMs).coerceIn(0.2f, 1f)  // (hardly any hits: as set)
    }

    /** The 2.5-6 kHz band raised: less Presence; lowered: more. */
    internal fun presence(base: Float, e: FloatArray): Float = (base - 60f * e[SongAnalysis.E_PRESENCE]).coerceIn(0f, 75f)

    /** The top octave lost (expansion pulls it down): a little more Air; gained: less. */
    internal fun air(base: Float, e: FloatArray): Float = (base - 10f * (e[SongAnalysis.E_TOP] + 0.2f)).coerceIn(0f, 15f)
}

/**
 * Brings one song's analysis up to date (both apps' scanners): pass 1 ([measure], with the gain in
 * dB the meter sees) when the file or its ReplayGain [gain] changed; the effects at
 * [AutoProfile.REFERENCE] on a section ([play] with from / length in seconds and effects = true), once; and with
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
    play: (values: FloatArray, order: IntArray, gain: Float, opening: FloatArray?, fromSeconds: Float, seconds: Float, effects: Boolean) -> FloatArray?,
    measuredGain: ((SongAnalysis) -> Float?)? = null,
): SongAnalysis? {
    val base = params.unheld
    val sameFile = old?.takeIf { it.size == size && it.modified == modified }
    // A file without ReplayGain tags gets the gain from its measured loudness ([measuredGain]): from
    // an earlier analysis if there is one, else from pass 1 below.
    var g = sameFile?.takeIf { it.hasLoudness }?.let { measuredGain?.invoke(it) } ?: gain
    var a = sameFile?.takeIf { it.inputGain == g }
    var learned = false
    if (a == null || !a.hasResolution || !a.hasLoudness) {
        val preGainDb = if (base.enabled) base.preGainDb else 0f
        var fresh = SongAnalysis.fromMeasure(size, modified, measure(20f * log10(g) + preGainDb) ?: return null, g)
        val measured = measuredGain?.invoke(fresh)
        if (measured != null && measured != g) {
            // Its loudness is known only now: measured again at the gain it will play with.
            g = measured
            fresh = SongAnalysis.fromMeasure(size, modified, measure(20f * log10(g) + preGainDb) ?: return null, g)
            a = sameFile?.takeIf { it.inputGain == g }
        }
        // (an analysis from before the true resolution / loudness keeps its effects and limiter level)
        a = a?.copy(
            bitsUsed = fresh.bitsUsed, cliffHz = fresh.cliffHz, fileBits = fresh.fileBits, rate = fresh.rate, peakDb = fresh.peakDb,
            loudnessLufs = fresh.loudnessLufs,
        ) ?: fresh
        learned = true
    }
    if (!base.processes) return a.takeIf { learned }  // (the true resolution is shown with the engine off too)
    if (base.autoPerSong && a.needsEffects) {
        val ref = AutoProfile.REFERENCE
        val section = a.seconds >= 60f
        // Started fresh (as tuned): the section's own dynamics, not the song's intro.
        val r = play(
            ref.toNativeValues(a.clipped), ref.toNativeOrder(), g, null,
            if (section) a.seconds * SongAnalysis.SECTION_FROM else 0f, if (section) SongAnalysis.SECTION_SECONDS else 0f, true,
        ) ?: return if (learned) a else null
        val e = r.copyOfRange(1, 1 + SongAnalysis.EFFECTS_SIZE)
        // The level at the song's own settings, which the first play works out: the same section again.
        e[SongAnalysis.E_LEVEL] = 0f
        val level = play(
            AutoProfile.apply(ref, e).toNativeValues(a.clipped), ref.toNativeOrder(), g, null,
            if (section) a.seconds * SongAnalysis.SECTION_FROM else 0f, if (section) SongAnalysis.SECTION_SECONDS else 0f, false,
        ) ?: return if (learned) a else null
        // (quieter because the limiter holds it down: turning it up would only make it hold more)
        val change = level[1 + SongAnalysis.E_LEVEL]
        e[SongAnalysis.E_LEVEL] = if (level[0] < -0.1f) max(change, 0f) else change
        a = a.copy(effectsKey = SongAnalysis.EFFECTS_VERSION, effects = e)
        learned = true
    }
    // (The convolution filter isn't part of the analysis; the boost's limiter doesn't hold a level.)
    if (wantHold && base.limiterOn && !base.convActive && base.boost == 0) {
        val played = if (base.autoPerSong) AutoProfile.apply(base, a) else base
        val values = played.toNativeValues(a.clipped)
        val order = played.toNativeOrder()
        if (a.holdFor(values, order, g) == null) {
            val hold = play(values, order, g, a.opening, 0f, 0f, false)?.get(0)
            if (hold != null && hold <= 0f) {
                a = a.copy(holdKey = SongAnalysis.holdKey(values, order, g), holdDb = hold)
                learned = true
            }
        }
    }
    return if (learned) a else null
}

/**
 * ReplayGain for files without ReplayGain tags, from the analysis' integrated loudness (ReplayGain
 * 2.0's reference, -18 LUFS). Tags always win: a file with any ReplayGain tag uses its tags only.
 * As with tags, the players only ever lower the volume. Shared with the Windows app.
 */
object MeasuredGain {
    const val REFERENCE_LUFS = -18f
    /** Quieter than this (near silence, a test tone's tail): no gain from it. */
    private const val MIN_LUFS = -70f

    /** Each song's album (its songs' files, in order; a CUE image is one file), by file. Set from the library. */
    @Volatile var albums: Map<String, List<String>> = emptyMap()
        private set

    fun setLibrary(albumFiles: List<List<String>>) {
        val m = HashMap<String, List<String>>()
        for (files in albumFiles) {
            val distinct = files.distinct()
            for (f in distinct) m[f] = distinct
        }
        albums = m
    }

    /** The track gain in dB, or null if not measured (or silent). */
    fun trackDb(a: SongAnalysis?): Float? =
        a?.takeIf { it.hasLoudness && it.loudnessLufs > MIN_LUFS }?.let { REFERENCE_LUFS - it.loudnessLufs }

    /**
     * The album gain in dB: the album's loudness as the length-weighted power mean of its songs'
     * (close to measuring the album as one: they differ only in how the gates fall). Null until
     * every song of the album is measured, so it doesn't drift while the album is analysed.
     */
    fun albumDb(songs: List<SongAnalysis?>): Float? {
        if (songs.isEmpty() || songs.any { it == null || !it.hasLoudness }) return null
        var energy = 0.0
        var seconds = 0.0
        for (s in songs) {
            if (s!!.loudnessLufs <= MIN_LUFS || s.seconds <= 0f) continue
            energy += s.seconds * 10.0.pow(s.loudnessLufs / 10.0)
            seconds += s.seconds
        }
        if (seconds <= 0.0) return null
        return REFERENCE_LUFS - (10.0 * log10(energy / seconds)).toFloat()
    }

    /**
     * The gain in dB for [file] ([analysis] is its own; [analysisOf] the others'): album gain in album
     * mode (track gain until the whole album is measured), track gain otherwise. Null = none.
     */
    fun db(file: String, analysis: SongAnalysis?, album: Boolean, analysisOf: (String) -> SongAnalysis?): Float? {
        val track = trackDb(analysis) ?: return null
        if (!album) return track
        val songs = albums[file] ?: return track
        return albumDb(songs.map { if (it == file) analysis else analysisOf(it) }) ?: track
    }

    /** Linear: 10^(dB/20), at most 1 (never boosts); 1 for none. */
    fun linear(db: Float?): Float = if (db == null) 1f else 10.0.pow(db / 20.0).toFloat().coerceIn(0f, 1f)
}
