package com.allmeyn.player.audio

import android.content.Context
import android.os.Handler
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.allmeyn.player.usb.UsbAudioDriver
import com.allmeyn.player.usb.UsbAudioOutputProvider
import com.allmeyn.player.usb.UsbDacManager

/**
 * - Prefers the FFmpeg audio decoder (FLAC, ALAC, MP3, AAC, AC-3, E-AC-3, DTS, TrueHD; built on the
 *   app's own FFmpeg, see cpp/media3_ffmpeg)
 *   over the phone's MediaCodec, so decoding is consistent across devices and high-res isn't
 *   silently truncated by vendor decoders. Falls back to MediaCodec for anything FFmpeg can't do.
 * - Wraps the audio sink with [CaptureAudioSink] so plugins see every buffer before output.
 * - Gives the sink a [UsbAudioOutputProvider], so output goes to the custom USB driver when it's
 *   on and to a normal AudioTrack otherwise.
 * - Wraps the audio renderers with [SongTaggingRenderer], so the sink knows which song each stream
 *   is (song analysis).
 */
@UnstableApi
class AllMeynRenderersFactory(
    context: Context,
    private val usbDac: UsbDacManager,
    private val usbDriver: UsbAudioDriver,
) : DefaultRenderersFactory(context) {

    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_PREFER)
        // Keeps 24/32-bit sources at full resolution instead of truncating them to 16-bit.
        setEnableAudioFloatOutput(FLOAT_OUTPUT)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink? {
        // Same as DefaultRenderersFactory's sink, plus our output provider.
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
            .setAudioOutputProvider(UsbAudioOutputProvider(context, usbDriver))
            .build()
        return CaptureAudioSink(sink, usbDac::onPcmConfigured) { usbDriver.isActive }
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val from = out.size
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        val sink = audioSink as? CaptureAudioSink ?: return
        for (i in from until out.size) out[i] = SongTaggingRenderer(out[i], sink)
    }

    companion object {
        const val FLOAT_OUTPUT = true
    }
}
