package com.allmeyn.player.dsp

import kotlin.math.roundToInt

// Pure Kotlin (no Android): also compiled into the Windows app (desktop/build.gradle.kts, sharedSources).

/** The processors of the chain; [id] matches the native Processor enum. */
enum class DspProcessor(val id: Int, val label: String) {
    COMPANDER(0, "Compressor / Expander"),
    BASS(1, "Bass Restoration"),
    IMPACT(2, "Impact Restoration"),
    VOCAL(3, "Vocal & Detail Restoration"),
}

/**
 * All DSP settings. Ranges follow Tetra-Expand, except [expansionPercent], which also goes
 * negative for compression. [enabled] is the Restoration Engine's switch (the De-clipper, the four
 * processors and Volume); the Headphone EQ ([eqOn]) and Convolution EQ ([convOn]) have their own and
 * work with it off. The true-peak limiter ([limiterOn], -1 dBTP) protects whatever is processed,
 * engine or EQ, but on its own doesn't make the chain process. Nothing processing ([processes] false) = untouched audio (bit-perfect through
 * the USB driver), and DSD plays as native DSD / DoP again.
 */
data class DspParams(
    val enabled: Boolean = false,
    /** Pre-gain, first in the chain: headroom so the processing after it isn't overdriven. */
    val preGainDb: Float = -8f,
    /** De-clipper: rebuilds hard-clipped peaks, right after Pre-gain. */
    val declipOn: Boolean = false,
    /**
     * De-clipper Auto: rebuilds clips only in songs the song analysis found clipped (the stage runs,
     * with its ~12 ms delay, for every song; [declipOn] on rebuilds in every song).
     */
    val declipAuto: Boolean = false,
    /**
     * Auto settings per song: each analysed song plays with its own Dynamics, Impact, Bass
     * (switched on and off too), Presence, Air, Transitions and Release ([AutoProfile]); songs not analysed yet use the sliders.
     */
    val autoPerSong: Boolean = true,
    /**
     * Auto settings per song's dynamics rating: Standard (false) or Gentle (true), which rates every
     * song as less squashed, so it's restored less (native Params::gentleRating). Only with auto on.
     */
    val gentleRating: Boolean = false,
    val companderOn: Boolean = true,
    val expansionPercent: Float = 50f,   // -50..+50
    val transitionDb: Float = 0f,        // -12..+12: pivot, dB from each band's own average level in the song
    val hfTransitionDb: Float = 0f,      // -10..+10
    val bassOn: Boolean = false,  // it trims bass body between hits: off by default (user heard less bass)
    val bassPercent: Float = 25f,        // 0..100
    val bassTransitionDb: Float = 0f,    // -12..+12: the bass band's pivot, dB from its average in the song
    val impactOn: Boolean = true,
    val impactPercent: Float = 30f,      // 0..100
    val impactReleaseMs: Float = 200f,   // 25..1500
    val vocalOn: Boolean = true,
    val presencePercent: Float = 50f,    // 0..100
    val detailPercent: Float = 25f,      // 0..100
    val airPercent: Float = 5f,         // 0..100
    /**
     * Deep Bass: adds the octave below the upper bass (23-52 Hz), only as far as the song lacks it. It
     * makes new bass rather than restoring dynamics: off by default.
     */
    val deepBassOn: Boolean = false,
    val deepBassPercent: Float = 75f,    // 0..100 (75: the user's choice by ear): how loud the deep bass should be against the upper bass
    /**
     * Harshness Control: turns down only the moments that stick out, sharp "s" sounds above all. The
     * engine's last stage, so it also catches what the others sharpen.
     */
    val harshOn: Boolean = false,
    val harshPercent: Float = 50f,       // 0..100: how early it acts (50: the user's choice by ear)
    val volumeDb: Float = 0f,            // -40..+10
    /** True-peak limiter at -1 dBTP, last (replaced Soft Clip). On by default: a safety net. */
    val limiterOn: Boolean = true,
    /** Headphone EQ (parametric, after the processors and before Volume and the limiter). */
    val eqOn: Boolean = false,
    val eq: EqProfile = EqProfile(),
    /** Convolution EQ (right after the parametric one): an impulse response or a GraphicEQ. */
    val convOn: Boolean = false,
    val conv: ConvolutionFilter = ConvolutionFilter(),
    val convGainDb: Float = 0f,          // -30..+10
    val order: List<DspProcessor> = CHAIN,
    /**
     * Crossfeed for headphones (before the Headphone EQ, independent of the Restoration Engine):
     * 0 off, 1 Low, 2 Medium, 3 High ([CROSSFEED_LEVELS]).
     */
    val crossfeed: Int = 0,
    /**
     * Low-volume listening (independent of the Restoration Engine): stronger bass the further the
     * output's volume is below the usual one ([OutputEngineStore.usualDb]), as the ear needs.
     * 100 % = ISO 226's curves in full.
     */
    val lowVolumeOn: Boolean = false,
    val lowVolumePercent: Float = 75f,
    /** (Not saved) how far the volume is below the usual one now, dB. */
    val lowVolumeDropDb: Float = 0f,
    /**
     * Loudness boost of the output in use (independent of the Restoration Engine): 0 off, or an index
     * into [BOOST_LEVELS]. Makes up for Pre-gain and adds [BOOST_DB] on top. Always each output's own:
     * kept in [OutputEngineStore], not with these settings.
     */
    val boost: Int = 0,
    /**
     * Hold-to-compare (not saved): while held, the chain plays the music untouched by the Restoration
     * Engine, crossfeed and the EQs, turned down or up to their loudness, so the two compare fairly.
     */
    val compare: Boolean = false,
    /** (Not saved) this song plays with settings saved for it or its album ([SongSettings]), not auto ones. */
    val ownSettings: Boolean = false,
    /** Hold to hear the changes (not saved): only what the Restoration Engine adds, in place of the music. */
    val delta: Boolean = false,
) {
    companion object {
        /**
         * The Restoration Engine's fixed order (user's choice, 2026-12-02): Vocal & Detail, Bass,
         * Impact, then Compressor / Expander. It used to be draggable; saved orders are ignored.
         */
        val CHAIN = listOf(DspProcessor.VOCAL, DspProcessor.BASS, DspProcessor.IMPACT, DspProcessor.COMPANDER)
    }

    /** Clamped to the valid ranges, in the fixed [CHAIN] order. */
    fun sanitized(): DspParams {
        return copy(
            expansionPercent = expansionPercent.coerceIn(-50f, 50f),
            transitionDb = transitionDb.coerceIn(-12f, 12f),
            hfTransitionDb = hfTransitionDb.coerceIn(-10f, 10f),
            bassPercent = bassPercent.coerceIn(0f, 100f),
            bassTransitionDb = bassTransitionDb.coerceIn(-12f, 12f),
            impactPercent = impactPercent.coerceIn(0f, 100f),
            impactReleaseMs = impactReleaseMs.coerceIn(25f, 1500f),
            presencePercent = presencePercent.coerceIn(0f, 100f),
            detailPercent = detailPercent.coerceIn(0f, 100f),
            airPercent = airPercent.coerceIn(0f, 100f),
            deepBassPercent = deepBassPercent.coerceIn(0f, 100f),
            harshPercent = harshPercent.coerceIn(0f, 100f),
            volumeDb = volumeDb.coerceIn(-40f, 10f),
            preGainDb = preGainDb.coerceIn(-12f, 0f),
            crossfeed = crossfeed.coerceIn(0, 3),
            lowVolumePercent = lowVolumePercent.coerceIn(0f, 100f),
            boost = boost.coerceIn(0, BOOST_LEVELS.lastIndex),
            eq = eq.sanitized(),
            convGainDb = convGainDb.coerceIn(-30f, 10f),
            order = CHAIN,
        )
    }

    /** The Restoration Engine's processors that are switched on, in chain order (whether or not the engine is). */
    val processorsOn: List<DspProcessor> get() = CHAIN.filter {
        when (it) {
            DspProcessor.VOCAL -> vocalOn
            DspProcessor.BASS -> bassOn
            DspProcessor.IMPACT -> impactOn
            DspProcessor.COMPANDER -> companderOn
        }
    }

    /** What Settings → Sound lists as on: the De-clipper, then the processors, in chain order. */
    val stagesOn: List<String> get() =
        listOfNotNull(if (declipOn) DECLIPPER_LABEL else if (declipAuto) "$DECLIPPER_LABEL (Auto)" else null) +
            CHAIN.mapNotNull {
                when {
                    it == DspProcessor.BASS && autoPerSong -> if (bassPercent > 0f) "${it.label} (Auto)" else null
                    it in processorsOn -> it.label
                    else -> null
                }
            } + listOfNotNull(if (deepBassOn) DEEP_BASS_LABEL else null, if (harshOn) HARSHNESS_LABEL else null)

    /** The Restoration Engine changes the audio (on, with Pre-gain, the De-clipper, a processor or a volume change). */
    val restorationActive: Boolean get() = enabled && (preGainDb != 0f || declipOn || declipAuto || companderOn || bassOn || impactOn || vocalOn || deepBassOn || harshOn || volumeDb != 0f)

    /** Whether the chain changes the audio at all: the Restoration Engine or either EQ. */
    val processes: Boolean get() = restorationActive || eqActive || convActive || crossfeed > 0 || lowVolumeOn || BOOST_DB[boost] > 0f

    /** How much stronger low-volume listening makes the bass now, dB: 0.53 per dB of volume at 100 %, 12 at most. */
    val lowVolumeShelfDb: Float get() = if (lowVolumeOn) (0.53f * lowVolumePercent / 100f * lowVolumeDropDb).coerceIn(0f, 12f) else 0f

    /** Without the hold buttons (compare, the changes) and the volume of the moment: what the settings are. */
    val unheld: DspParams get() = copy(compare = false, delta = false, lowVolumeDropDb = 0f)

    /** The convolution EQ changes the audio (on, with a filter). */
    val convActive: Boolean get() = convOn && conv.isSet

    /** The headphone EQ changes the audio (on, with filters or a preamp). */
    val eqActive: Boolean get() = eqOn && (eq.bands.isNotEmpty() || eq.preampDb != 0f)

    /**
     * The layout NativeDsp.setParams expects. The Restoration Engine's switch is applied here (the
     * De-clipper, its processors and Volume go as off while it is), so the engines need no master
     * switch. The limiter goes as set: it guards the EQs too (the chain only runs when [processes]).
     * [songClipped]: the song analysis found the current song clipped (De-clipper Auto rebuilds it).
     * [deemphasis]: the current song is a pre-emphasised CD (de-emphasised first, engine on or off).
     */
    fun toNativeValues(songClipped: Boolean = false, deemphasis: Boolean = false) = floatArrayOf(
        if (enabled && companderOn) 1f else 0f, expansionPercent, transitionDb, hfTransitionDb,
        if (enabled && bassOn) 1f else 0f, bassPercent, bassTransitionDb,
        if (enabled && impactOn) 1f else 0f, impactPercent, impactReleaseMs,
        if (enabled) volumeDb else 0f, if (limiterOn) 1f else 0f,
        if (enabled && vocalOn) 1f else 0f, presencePercent, detailPercent, airPercent,
        // 16..: headphone EQ: on, preamp, band count, then (type, Hz, dB, Q) per band
        if (eqOn) 1f else 0f, eq.preampDb, eq.bands.size.toFloat(),
        *eq.bands.flatMap { listOf(it.type.id.toFloat(), it.freqHz, it.gainDb, it.q) }.toFloatArray(),
        // then: convolution on (the filter itself goes separately: NativeDsp.setConvolution)
        if (convActive) 1f else 0f,
        // then: the De-clipper (on, or Auto), Pre-gain, hold-to-compare, whether the De-clipper rebuilds
        if (enabled && (declipOn || declipAuto)) 1f else 0f,
        if (enabled) preGainDb else 0f,
        if (processes && compare) 1f else 0f,
        if (declipOn || songClipped) 1f else 0f,
        // then the Gentle dynamics rating, crossfeed (0 off .. 3 High), hold to hear the changes
        if ((autoPerSong || ownSettings) && gentleRating) 1f else 0f,
        crossfeed.coerceIn(0, 3).toFloat(),
        if (restorationActive && delta && !compare) 1f else 0f,
        if (deemphasis) 1f else 0f,
        // then Deep Bass: on, amount
        if (enabled && deepBassOn) 1f else 0f, deepBassPercent,
        // then Harshness Control: on, amount
        if (enabled && harshOn) 1f else 0f, harshPercent,
        // then low-volume listening: the bass shelf now, dB
        lowVolumeShelfDb,
        // then, only while it's on, the loudness boost (dB on top of making up for Pre-gain)
        *(if (boost > 0) floatArrayOf(BOOST_DB[boost]) else floatArrayOf()),
    )

    fun toNativeOrder() = order.map { it.id }.toIntArray()

    /** "50 % (ratio 1:1.25 below 150 Hz)". (Numbers formatted on their own: a literal "%" in a format string crashes.) */
    val bassLabel: String get() =
        "${bassPercent.roundToInt()} % (ratio 1:${"%.2f".format(1f + bassPercent / 100f * 0.5f)} below 150 Hz)"

    /** "50 % (6 dB under the upper bass)". */
    val deepBassLabel: String get() = "${deepBassPercent.roundToInt()} %" + when {
        deepBassPercent < 1f -> ""
        deepBassPercent > 99f -> " (as loud as the upper bass)"
        else -> " (${"%.0f".format(-20f * kotlin.math.log10(deepBassPercent / 100f))} dB under the upper bass)"
    }

    /** "50 % (up to +6 dB)". */
    val impactLabel: String get() = "${impactPercent.roundToInt()} % (up to +${"%.0f".format(impactPercent / 100f * 12f)} dB)"

    /** Compression/expansion ratio for display: "1:1.25" (expand) or "1.33:1" (compress). */
    val ratioLabel: String get() {
        val r = 1f + expansionPercent / 100f
        return when {
            r >= 1f -> "1:%.2f".format(r)
            else -> "%.2f:1".format(1f / r)
        }
    }
}

/** Crossfeed's settings, by [DspParams.crossfeed]: off, then Low (bs2b's Jan Meier), Medium (Chu Moy), High (bs2b's default). */
val CROSSFEED_LEVELS = listOf("Off", "Low", "Medium", "High")

/** The loudness boost's steps, by [DspParams.boost], and how much louder than the engine off each plays (before the limiter), dB. */
val BOOST_LEVELS = listOf("Off", "Normal", "Strong", "Extra")
val BOOST_DB = listOf(0f, 0f, 3f, 6f)

/**
 * Saved-settings key marking settings saved since the EQs got their own switch. Before that the
 * master switch (now the Restoration Engine's) also gated both EQs.
 */
const val EQ_INDEPENDENT = "eqIndependent"

const val DECLIPPER_LABEL = "De-clipper"
const val DEEP_BASS_LABEL = "Deep Bass"
const val HARSHNESS_LABEL = "Harshness Control"

/** The Harshness Control section's line: what it's turning down ([db]: DspMeters.harshDb). */
fun harshnessLine(db: Float): String =
    if (db > -0.5f) "Nothing sharp right now" else "Softening a sharp moment: ${"%.0f".format(db)} dB"

/** The Deep Bass section's line: what it adds to the song playing ([db]: DspMeters.deepBassDb). */
fun deepBassLine(db: Float): String =
    if (db <= -30f) "Nothing added: no deep bass is missing here"
    else "Adding deep bass, ${"%.0f".format(kotlin.math.abs(db))} dB under the upper bass"

/** The Restoration Engine screen's line while hold-to-compare plays the original. */
fun compareLabel(matchDb: Float): String {
    val db = kotlin.math.abs(matchDb)
    return when {
        db < 0.05f -> "Playing the original, at the same loudness"
        matchDb < 0 -> "Playing the original, turned down ${"%.1f".format(db)} dB to match"
        else -> "Playing the original, turned up ${"%.1f".format(db)} dB to match"
    }
}

/** The Restoration Engine screen's line about how much this song is being restored. */
fun restoreLabel(amount: Float): String =
    if (amount >= 0.95f) "Restoring fully: this song has lost dynamics"
    else "Restoring ${(amount * 100).toInt().coerceIn(0, 100)} %: this song is already dynamic, so it gets less"

/**
 * Settings saved before the EQs had their own switch: with the master switch off the EQs weren't
 * heard, so they're switched off too — nothing sounds different after the update.
 */
fun DspParams.fromSharedMaster(): DspParams = if (enabled) this else copy(eqOn = false, convOn = false)

/** Meter readings from the playback thread (NativeDsp layout). */
data class DspMeters(
    val companderDb: FloatArray = FloatArray(4),
    val bassDb: Float = 0f,
    val impactDb: FloatArray = FloatArray(4),
    val outputPeak: Float = 0f,
    val vocalDb: Float = 0f,
    /** Treble cutoff Air is working with; 0 = full-range source. */
    val airCutoffHz: Float = 0f,
    /** Clipped peaks the De-clipper rebuilt per second (per channel, smoothed). */
    val declipPerSecond: Float = 0f,
    /** The limiter's deepest gain reduction in the last buffer (dB, <= 0). */
    val limiterDb: Float = 0f,
    /** 0..1: how much restoring this song gets (less when it's already dynamic). */
    val restoreAmount: Float = 1f,
    /** Gain (dB) that brings the untouched music to the engine's loudness for hold-to-compare. */
    val compareDb: Float = 0f,
    /** What Deep Bass adds, dB against the upper bass; -60 = nothing. */
    val deepBassDb: Float = -60f,
    /** Harshness Control's latest cut (dB, 0 = none). */
    val harshDb: Float = 0f,
    /** The measured effects of the song heard, when Auto settings per song corrects for them ([AutoProfile]; not native). */
    val songEffects: FloatArray? = null,
) {
    companion object {
        fun from(m: FloatArray) = DspMeters(
            m.copyOfRange(0, 4), m[4], m.copyOfRange(5, 9), m[9], m[10], m[11],
            m.getOrElse(12) { 0f }, m.getOrElse(13) { 0f }, m.getOrElse(14) { 1f }, m.getOrElse(15) { 0f }, m.getOrElse(16) { -60f }, m.getOrElse(17) { 0f },
        )
    }
}
