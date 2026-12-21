package com.allmeyn.player.dsp

/**
 * One song's analysis, made ahead of playback (cpp/dsp/song_analysis.h) and remembered:
 * - [opening]: what the dynamics meter knows after the song's first 15 s of music, so restoring
 *   heads for the right amount from the song's first second;
 * - [clipsPerSecond]: clipped peaks found in the whole song (De-clipper Auto rebuilds them in songs
 *   at or above [AUTO_DECLIP_PER_SECOND]);
 * - [holdDb]: the level the true-peak limiter ends up holding over the whole song, for the settings
 *   and input gain summed up in [holdKey], so it can hold that from the start instead of stepping
 *   down mid-song (> 0 = not measured).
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
) {
    val clipped: Boolean get() = clipsPerSecond >= AUTO_DECLIP_PER_SECOND
    val hasHold: Boolean get() = holdDb <= 0f

    /** The limiter level, if it was measured for exactly these [values] / [order] / [gain]. */
    fun holdFor(values: FloatArray, order: IntArray, gain: Float): Float? =
        if (hasHold && holdKey == holdKey(values, order, gain)) holdDb else null

    fun toLine(key: String): String = listOf(
        key, size, modified, seconds, clipsPerSecond,
        opening?.joinToString(",") ?: "-", inputGain, holdKey, holdDb,
    ).joinToString("\t")

    // FloatArray: compare by contents (data class equality is by reference for arrays).
    override fun equals(other: Any?): Boolean = other is SongAnalysis && size == other.size && modified == other.modified &&
        seconds == other.seconds && clipsPerSecond == other.clipsPerSecond && inputGain == other.inputGain &&
        holdKey == other.holdKey && holdDb == other.holdDb && (opening?.contentEquals(other.opening) ?: (other.opening == null))
    override fun hashCode(): Int = listOf(size, modified, seconds, clipsPerSecond, inputGain, holdKey, holdDb).hashCode() * 31 +
        (opening?.contentHashCode() ?: 0)

    companion object {
        /** Clipped peaks per second (per channel) from which De-clipper Auto rebuilds a song (native kAutoDeclipPerSecond). */
        const val AUTO_DECLIP_PER_SECOND = 1.0f
        /** Opening values: psrDb, meanDb, varDb, micro, macro. */
        const val OPENING_SIZE = 5

        /** Sums up what the limiter level depends on: the chain's values and order, and the gain before it. */
        fun holdKey(values: FloatArray, order: IntArray, gain: Float): Int =
            (values.contentHashCode() * 31 + order.contentHashCode()) * 31 + gain.toBits()

        /** A remembered line back ([key] to the analysis); null if it doesn't parse. */
        fun fromLine(line: String): Pair<String, SongAnalysis>? {
            val f = line.split('\t')
            if (f.size != 9) return null
            return try {
                val opening = if (f[5] == "-") null else f[5].split(',').map { it.toFloat() }.toFloatArray()
                if (opening != null && opening.size != OPENING_SIZE) return null
                f[0] to SongAnalysis(f[1].toLong(), f[2].toLong(), f[3].toFloat(), f[4].toFloat(), opening, f[6].toFloat(), f[7].toInt(), f[8].toFloat())
            } catch (e: NumberFormatException) {
                null
            }
        }

        /** From NativeDsp.analysisMeasure's array. */
        fun fromMeasure(size: Long, modified: Long, m: FloatArray, inputGain: Float): SongAnalysis = SongAnalysis(
            size, modified, seconds = m[0], clipsPerSecond = m[1],
            opening = if (m[2] != 0f) m.copyOfRange(3, 3 + OPENING_SIZE) else null,
            inputGain = inputGain,
        )
    }
}
