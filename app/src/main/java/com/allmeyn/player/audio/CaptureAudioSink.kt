package com.allmeyn.player.audio

import com.allmeyn.player.library.PreEmphasis
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.allmeyn.player.decode.DecodeRegistry
import com.allmeyn.player.playback.ReplayGain
import com.allmeyn.player.plugin.PcmFormat
import com.allmeyn.player.plugin.PluginHost
import com.allmeyn.player.dsp.AirSource
import com.allmeyn.player.dsp.AutoProfile
import com.allmeyn.player.dsp.DspMeters
import com.allmeyn.player.dsp.ConvKind
import com.allmeyn.player.dsp.ConvolutionFiles
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.SongSettings
import com.allmeyn.player.dsp.NativeDsp
import com.allmeyn.player.dsp.SongAnalysis
import com.allmeyn.player.playback.SongAnalyses
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wraps the real AudioSink and taps every decoded PCM buffer for [PluginHost], then applies
 * ReplayGain and the DSP chain (dsp/), in that order.
 *
 * DSP: float audio (FFmpeg output) is processed in place. Integer audio (WAV, APE, WavPack) is
 * converted to float while the DSP is active, and the real sink is configured for float then; with
 * the DSP off it passes through untouched (bit-perfect through the USB driver). DoP / native DSD is
 * never processed (with the DSP on, DSD is decoded to PCM instead: see PlaybackService).
 *
 * Why a sink wrapper instead of an AudioProcessor: Media3's DefaultAudioSink skips custom
 * AudioProcessors for high-resolution PCM when float output is enabled, so a processor would miss
 * 24/32-bit files. Tapping handleBuffer() sees every PCM stream in its native decoded format.
 *
 * Runs on the playback thread.
 */
@UnstableApi
class CaptureAudioSink(
    sink: AudioSink,
    private val onPcmConfigured: (format: PcmFormat) -> Unit,
    /** True while output goes to the bit-perfect USB driver: no ReplayGain then. */
    private val bitPerfectOutput: () -> Boolean = { false },
) : ForwardingAudioSink(sink) {

    private var isPcm = false

    // ReplayGain of the song being configured. Media3 configures the sink for each new song right
    // before that song's first buffer (FFmpeg rebuilds its decoder per song), so the gain switches
    // exactly at the join. Formats we decode ourselves carry no tags here; DecodingDataSource
    // scales those.
    private var gains = ReplayGain.Gains()
    private var encoding = C.ENCODING_INVALID
    // A song without tags: the gain from its measured loudness, fixed when the song starts (so it
    // never changes mid-song if the song is analysed while it plays). Not for DoP / native DSD.
    private var noReplayGain = false
    private var measuredKey: String? = null
    private var measuredGain = 1f

    // handleBuffer() is called repeatedly with the same buffer until the sink accepts it all,
    // so remember what we've already delivered to avoid double-capturing.
    private var lastBuffer: ByteBuffer? = null
    private var lastPresentationTimeUs = C.TIME_UNSET

    // ---- DSP ----
    private var sourceFormat: Format? = null
    private var savedConfig: AudioSink.AudioSinkConfig? = null  // the song's, for reconfiguring the real sink
    private var realPcm = false            // audio the DSP may process: PCM, 1-2 ch, not DoP / native DSD
    private var floatSink = false          // the real sink is configured for float (converted int input)
    private var chain = 0L
    private var chainRate = 0
    private var chainChannels = 0
    private var paramsVersion = -1
    private var sourceVersion = -1
    /** The convolution filter (and gain) the chain was given; rebuilt when it or the chain changes. */
    private var convKey: Any? = null
    private var convertBuffer: ByteBuffer? = null  // int -> float conversion (direct, little-endian)
    private var pendingOut: ByteBuffer? = null     // converted buffer still being fed to the sink
    private val meterValues = FloatArray(NativeDsp.METER_COUNT)

    // ---- Song analysis (playback/SongScanner) ----
    /** Each stream's song (URI), by output offset, from [SongTaggingRenderer]. */
    private val songsByOffset = object : LinkedHashMap<Long, String?>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String?>?) = size > 16
    }
    private var song: String? = null
    /** A song started (or a new chain): its analysis goes to the chain before its audio. */
    private var seedPending = true
    /** De-clipper Auto: the song analysis found the current song clipped. */
    private var songClipped = false
    private var songSettingsVersion = -1
    private var songDeemph = false  // the current song is a pre-emphasised CD (PreEmphasis)
    /** The current song's analysis (null = none yet). */
    private var songAnalysis: SongAnalysis? = null

    /** From [SongTaggingRenderer]: the stream with [offsetUs] is [uri] (before its audio arrives). */
    fun expectSong(offsetUs: Long, uri: String?) {
        songsByOffset[offsetUs] = uri
        if (offsetUs == streamOffsetUs) song = uri
    }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val inputFormat = audioSinkConfig.format
        isPcm = MimeTypes.AUDIO_RAW == inputFormat.sampleMimeType
        if (isPcm) {
            val format = PcmFormat(
                encoding = inputFormat.pcmEncoding,
                sampleRate = inputFormat.sampleRate,
                channelCount = inputFormat.channelCount,
                bytesPerFrame = Util.getPcmFrameSize(inputFormat.pcmEncoding, inputFormat.channelCount),
                isDop = DecodeRegistry.dopActive && inputFormat.pcmEncoding == C.ENCODING_PCM_24BIT,
                isNativeDsd = DecodeRegistry.isNativeDsd(inputFormat.pcmEncoding, inputFormat.channelCount, inputFormat.sampleRate),
            )
            // Must happen before the AudioTrack is created inside super.configure()/handleBuffer()
            // so a USB DAC can be switched to the matching bit-perfect mode first.
            onPcmConfigured(format)
            PluginHost.dispatchConfigure(format)
            encoding = inputFormat.pcmEncoding
            gains = if (format.isDop || format.isNativeDsd) ReplayGain.Gains() else ReplayGain.fromMetadata(inputFormat.metadata)
            noReplayGain = format.isDop || format.isNativeDsd
        }
        if (!isPcm) { gains = ReplayGain.Gains(); noReplayGain = true }
        resetTap()
        sourceFormat = inputFormat
        savedConfig = audioSinkConfig
        realPcm = isPcm && inputFormat.channelCount in 1..2 &&
            inputFormat.pcmEncoding in DSP_ENCODINGS &&
            !(DecodeRegistry.dopActive && inputFormat.pcmEncoding == C.ENCODING_PCM_24BIT) &&
            !DecodeRegistry.isNativeDsd(inputFormat.pcmEncoding, inputFormat.channelCount, inputFormat.sampleRate)
        pendingOut = null
        floatSink = realPcm && encoding != C.ENCODING_PCM_FLOAT && DspSettings.live.processes
        if (!realPcm) releaseChain()
        super.configure(if (floatSink) asFloat(audioSinkConfig) else audioSinkConfig)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        publishMeters()
        if (isPcm && (buffer !== lastBuffer || presentationTimeUs != lastPresentationTimeUs)) {
            lastBuffer = buffer
            lastPresentationTimeUs = presentationTimeUs
            PluginHost.dispatchBuffer(buffer, presentationTimeUs)
            // After the plugins (they see the audio as decoded), once per buffer.
            val rg = if (!gains.isEmpty) ReplayGain.volumeFor(ReplayGain.pick(gains, ReplayGain.liveMode)) else measuredReplayGain()
            if (rg != 1f && !bitPerfectOutput()) ReplayGain.scale(buffer, encoding, rg)
            applyDsp(buffer, presentationTimeUs)
        }
        // A converted (float) copy is fed until the sink has taken all of it; the original buffer
        // counts as consumed only then.
        pendingOut?.let { out ->
            if (!super.handleBuffer(out, presentationTimeUs, encodedAccessUnitCount)) return false
            pendingOut = null
            buffer.position(buffer.limit())
            resetTap()
            return true
        }
        val consumed = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (consumed) resetTap()
        return consumed
    }

    /** The current song's ReplayGain from its measured loudness (it has no tags), worked out once per song. */
    private fun measuredReplayGain(): Float {
        val s = song
        val mode = ReplayGain.liveMode
        val key = "$s|$mode|$noReplayGain"
        if (key != measuredKey) {
            measuredKey = key
            // Our own decoders scale their formats in DecodingDataSource.
            measuredGain = if (s == null || noReplayGain || ReplayGain.decodedByUs(s)) 1f
            else ReplayGain.volumeFor(ReplayGain.measuredDb(s, mode))
        }
        return measuredGain
    }

    /** Runs the DSP chain on a new buffer (in place for float, into [pendingOut] for int). */
    private fun applyDsp(buffer: ByteBuffer, presentationTimeUs: Long) {
        val params = SongSettings.resolve(DspSettings.live, song)  // (settings saved for this song or its album)
        // A pre-emphasised CD is de-emphasised whatever the settings (it's how it's meant to sound).
        val deemph = song?.let { PreEmphasis.has(it) } == true
        if (deemph != songDeemph) { songDeemph = deemph; paramsVersion = -1 }
        val processing = realPcm && (params.processes || deemph)
        val src = sourceFormat ?: return
        val config = savedConfig ?: return
        // DSP switched on/off for integer audio: reconfigure the real sink at this buffer boundary.
        if (realPcm && encoding != C.ENCODING_PCM_FLOAT && processing != floatSink) {
            floatSink = processing
            super.configure(if (processing) asFloat(config) else config)
        }
        if (!processing) {
            if (chain != 0L) DspSettings.meters = null
            pendingMeters.clear()
            return
        }
        if (!ensureChain(src.sampleRate, src.channelCount)) return
        if (seedPending) {
            songAnalysis = song?.let { SongAnalyses.get(it) }
            val clipped = songAnalysis?.clipped == true
            paramsVersion = -1  // this song's De-clipper Auto / auto settings / own settings
            songClipped = clipped
        }
        // Auto settings per song: the analysed song's own Dynamics, Impact, Presence, Detail and Air.
        val auto = songAnalysis?.takeIf { params.autoPerSong && it.currentEffects != null }?.let { AutoProfile.apply(params, it) }
        val effective = auto ?: params
        if (paramsVersion != DspSettings.version || songSettingsVersion != SongSettings.version) {
            paramsVersion = DspSettings.version
            songSettingsVersion = SongSettings.version
            NativeDsp.setParams(chain, effective.toNativeValues(songClipped, songDeemph), effective.toNativeOrder())
            // Convolution EQ: build the filter for this chain when it changed (a few ms, between
            // buffers; the chain swaps it in without waiting).
            val key = if (params.convActive) params.conv to params.convGainDb else null
            if (key != convKey) {
                convKey = key
                giveConvolution(chain, params)
            }
        }
        if (seedPending) {
            seedPending = false
            songAnalysis?.let { seed(it, effective) }
        }
        if (sourceVersion != AirSource.version) {
            sourceVersion = AirSource.version
            val hint = AirSource.hint
            NativeDsp.setSource(chain, hint.lossy, hint.priorCutoffHz)
        }
        val target = if (floatSink) toFloat(buffer).also { pendingOut = it } else buffer
        val frames = target.remaining() / (4 * src.channelCount)
        if (frames > 0 && !NativeDsp.process(chain, target, target.position(), frames, meterValues)) {
            // Not a direct buffer (rare): process a direct copy and copy it back.
            val copy = directFloat(target.remaining())
            copy.put(target.duplicate()).flip()
            NativeDsp.process(chain, copy, 0, frames, meterValues)
            target.duplicate().put(copy)
        }
        // The sink plays this 0.25-0.75 s later: the reading waits for it (publishMeters).
        if (pendingMeters.size >= MAX_PENDING_METERS) pendingMeters.removeFirst()
        pendingMeters.addLast(presentationTimeUs + frames * 1_000_000L / src.sampleRate to DspMeters.from(meterValues).copy(songEffects = if (auto != null) songAnalysis?.currentEffects else null))
    }

    /**
     * Shows the meter reading of the audio being heard now, not of the audio just processed (the
     * sink buffers 0.25-0.75 s ahead, so the meters ran that far ahead of the music). Buffer times
     * and the sink's position are on the same media clock. Called on every handleBuffer (Media3
     * calls it every ~10 ms while playing, also when the sink is full).
     */
    private fun publishMeters() {
        if (pendingMeters.isEmpty()) return
        val now = super.getCurrentPositionUs(false)
        if (now == AudioSink.CURRENT_POSITION_NOT_SET) return
        var heard: DspMeters? = null
        while (pendingMeters.isNotEmpty() && pendingMeters.first().first <= now) heard = pendingMeters.removeFirst().second
        if (heard != null) DspSettings.meters = heard
    }
    private val pendingMeters = ArrayDeque<Pair<Long, DspMeters>>()

    /**
     * Hands the starting song's analysis to the chain: the dynamics meter starts from the song's
     * opening, and the limiter holds the song's level from its start if it was measured for exactly
     * these settings ([params]: with the song's auto settings, if on) and this ReplayGain (a little lower, for what the previous song leaves in the
     * chain at a gapless join).
     */
    private fun seed(a: SongAnalysis, params: DspParams) {
        val gain = when {
            // Our decoded formats scale in DecodingDataSource (same tags), never for the bit-perfect driver.
            gains.isEmpty -> if (bitPerfectOutput()) 1f else a.inputGain
            bitPerfectOutput() -> 1f
            else -> ReplayGain.volumeFor(ReplayGain.pick(gains, ReplayGain.liveMode))
        }
        val p = params.unheld
        val hold = a.holdFor(p.toNativeValues(songClipped), p.toNativeOrder(), gain)
        NativeDsp.seedSong(chain, a.opening, if (hold != null) hold - HOLD_MARGIN_DB else 1f)
    }

    private fun ensureChain(rate: Int, channels: Int): Boolean {
        if (chain != 0L && chainRate == rate && chainChannels == channels) return true
        releaseChain()
        seedPending = true
        chain = NativeDsp.create(rate, channels)
        chainRate = rate
        chainChannels = channels
        paramsVersion = -1
        convKey = null
        sourceVersion = -1
        return chain != 0L
    }

    private fun giveConvolution(chain: Long, params: DspParams) {
        val f = params.conv
        when {
            !params.convActive -> NativeDsp.setConvolution(chain, null, null, 0f, null, null, 0f)
            f.kind == ConvKind.GRAPHIC -> NativeDsp.setConvolution(
                chain, null, null, 0f,
                FloatArray(f.graphic.size) { f.graphic[it].hz }, FloatArray(f.graphic.size) { f.graphic[it].db }, params.convGainDb,
            )
            else -> {
                val ir = ConvolutionFiles.load(f.irFile)
                if (ir == null) NativeDsp.setConvolution(chain, null, null, 0f, null, null, 0f)
                else NativeDsp.setConvolution(chain, ir.channels[0], ir.channels.getOrNull(1), ir.rate.toFloat(), null, null, params.convGainDb)
            }
        }
    }

    private fun releaseChain() {
        if (chain != 0L) NativeDsp.destroy(chain)
        chain = 0L
        pendingMeters.clear()
        DspSettings.meters = null
    }

    private fun directFloat(bytes: Int): ByteBuffer {
        val b = convertBuffer?.takeIf { it.capacity() >= bytes }
            ?: ByteBuffer.allocateDirect(maxOf(bytes, 64 * 1024)).order(ByteOrder.nativeOrder()).also { convertBuffer = it }
        b.clear()
        return b
    }

    /** 16/24/32-bit little-endian integer PCM -> float, into the conversion buffer. */
    private fun toFloat(buffer: ByteBuffer): ByteBuffer {
        val inBytes = Util.getPcmFrameSize(encoding, 1)
        val samples = buffer.remaining() / inBytes
        val out = directFloat(samples * 4)
        val src = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var i = src.position()
        repeat(samples) {
            val v = when (encoding) {
                C.ENCODING_PCM_16BIT -> src.getShort(i) / 32768f
                C.ENCODING_PCM_24BIT -> ((src.get(i).toInt() and 0xFF) or ((src.get(i + 1).toInt() and 0xFF) shl 8) or
                    (src.get(i + 2).toInt() shl 16)) / 8_388_608f
                else -> src.getInt(i) / 2_147_483_648f
            }
            out.putFloat(v)
            i += inBytes
        }
        out.flip()
        return out
    }

    /**
     * Media3 sets this when the first audio of each song reaches the sink (the renderers'
     * processFirstSampleOfStream / onOutputStreamOffsetUsChanged); every song in the queue, and
     * each repeat, has its own offset, and a seek within a song keeps it. So a new offset = a new
     * song, exactly where its audio starts: the limiter lets go of the level it held.
     */
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        if (outputStreamOffsetUs != streamOffsetUs) {
            if (streamOffsetUs != C.TIME_UNSET && chain != 0L) NativeDsp.newSong(chain)
            streamOffsetUs = outputStreamOffsetUs
            song = songsByOffset[outputStreamOffsetUs]
            seedPending = true
        }
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }
    private var streamOffsetUs = C.TIME_UNSET

    override fun flush() {
        resetTap()
        pendingOut = null
        pendingMeters.clear()  // a seek: what was buffered won't be heard
        if (chain != 0L) NativeDsp.reset(chain)
        PluginHost.dispatchFlush()
        super.flush()
    }

    override fun reset() {
        resetTap()
        pendingOut = null
        releaseChain()
        super.reset()
    }

    override fun release() {
        resetTap()
        pendingOut = null
        releaseChain()
        PluginHost.dispatchRelease()
        super.release()
    }

    private fun resetTap() {
        lastBuffer = null
        lastPresentationTimeUs = C.TIME_UNSET
    }

    private companion object {
        /** Meter readings waiting to be heard (a buffer is >= ~1 ms, the sink holds <= 0.75 s). */
        const val MAX_PENDING_METERS = 1024
        /** The analysed limiter level is held this much lower (dB): margin for a gapless join. */
        const val HOLD_MARGIN_DB = 0.1f
        val DSP_ENCODINGS = setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
        /** The same configuration with float samples (its builder can't change the format). */
        @Suppress("DEPRECATION")  // (the buffer size is passed on as given)
        fun asFloat(c: AudioSink.AudioSinkConfig): AudioSink.AudioSinkConfig =
            AudioSink.AudioSinkConfig.Builder(c.format.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).build())
                .setPreferredBufferSizeOverride(c.preferredBufferSizeOverride)
                .setOutputChannelMapping(c.outputChannelMapping)
                .setTimeline(c.timeline)
                .setMediaPeriodId(c.mediaPeriodId)
                .build()
    }
}
