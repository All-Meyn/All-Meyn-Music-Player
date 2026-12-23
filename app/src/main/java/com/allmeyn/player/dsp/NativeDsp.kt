package com.allmeyn.player.dsp

import java.nio.ByteBuffer

/** JNI to the native DSP chain (cpp/dsp). Handles are opaque; only 0 means "none". */
object NativeDsp {
    init {
        System.loadLibrary("allmeyn_usb")
    }

    /** Number of floats [process] writes into its meters array. */
    const val METER_COUNT = 18

    @JvmStatic external fun create(sampleRate: Int, channels: Int): Long
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun reset(handle: Long)
    /** A new song begins: the limiter lets go of the level it held for the last one. */
    @JvmStatic external fun newSong(handle: Long)
    @JvmStatic external fun setParams(handle: Long, values: FloatArray, order: IntArray)

    /** The current song's source for Air (see [AirSource]). */
    /**
     * The convolution EQ's filter, built for the chain's rate and handed over (all null = none):
     * an impulse response (left, optional right, at irRate) or GraphicEQ points, plus a gain.
     * Takes a few ms: call between buffers, not inside one.
     */
    @JvmStatic external fun setConvolution(
        handle: Long, irLeft: FloatArray?, irRight: FloatArray?, irRate: Float,
        graphicHz: FloatArray?, graphicDb: FloatArray?, gainDb: Float,
    )

    @JvmStatic external fun setSource(handle: Long, lossy: Boolean, priorCutoffHz: Float)

    /** Interleaved float frames at byte [offset] of a direct [buffer], in place. False if not direct. */
    @JvmStatic external fun process(handle: Long, buffer: ByteBuffer, offset: Int, frames: Int, meters: FloatArray?): Boolean

    /**
     * The song that just started was analysed (see [SongAnalysis]): the dynamics meter starts from
     * [opening] (null = unknown) and the limiter holds [limiterDb] from its start (> 0 = unknown).
     * Right after [newSong] or a new chain, before the song's audio.
     */
    @JvmStatic external fun seedSong(handle: Long, opening: FloatArray?, limiterDb: Float)

    // ---- Song analysis (cpp/dsp/song_analysis.h), on a background thread -------------------
    /** Opens [fd] for analysis: [dsd] DSF/DFF, else through FFmpeg. 0 if unreadable / not 1-2 channels. */
    @JvmStatic external fun analysisOpen(fd: Int, dsd: Boolean): Long
    /** [sampleRate, channels]. */
    @JvmStatic external fun analysisInfo(handle: Long): IntArray
    /** A tag FFmpeg read (key any case); null for DSD or when missing. */
    @JvmStatic external fun analysisTag(handle: Long, key: String): String?
    /** Makes a running [analysisMeasure] / [analysisHold] on another thread give up. */
    @JvmStatic external fun analysisCancel(handle: Long)
    /** Pass 1: [seconds, clipsPerSecond, hasOpening, psrDb, meanDb, varDb, micro, macro, bitsUsed, cliffHz, fileBits, rate, peakDb, loudnessLufs], or null. */
    @JvmStatic external fun analysisMeasure(handle: Long, gainDb: Float): FloatArray?
    /**
     * Pass 2, played through the chain from [fromSeconds] for [seconds] (0: the whole song):
     * [limiterDb, hiDb, subDb, presenceDb, topDb, lraDb, restore], or null.
     */
    @JvmStatic external fun analysisPlay(
        handle: Long, values: FloatArray, order: IntArray, inputGain: Float, opening: FloatArray?, fromSeconds: Float, seconds: Float, effects: Boolean,
    ): FloatArray?
    @JvmStatic external fun analysisClose(handle: Long)
}
