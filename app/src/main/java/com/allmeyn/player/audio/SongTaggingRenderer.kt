package com.allmeyn.player.audio

import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream

/**
 * Wraps an audio renderer to tell [CaptureAudioSink] which song each stream is: the renderer gets
 * every stream with its output offset and media period, and passes that same offset to the sink
 * when the stream's first audio arrives (Media3 1.11.2: BaseRenderer.replaceStream ->
 * onStreamChanged -> AudioSink.setOutputStreamOffsetUs). So the sink knows exactly which song
 * starts, also gaplessly and 0.25-0.75 s before it's heard, and hands its analysis to the chain.
 *
 * Runs on the playback thread, like the sink. Told before delegating: a first stream sets the
 * sink's offset during enable() itself.
 */
@UnstableApi
class SongTaggingRenderer(renderer: Renderer, private val sink: CaptureAudioSink) : ForwardingRenderer(renderer) {

    private var timeline: Timeline = Timeline.EMPTY
    private val period = Timeline.Period()
    private val window = Timeline.Window()

    override fun setTimeline(timeline: Timeline) {
        this.timeline = timeline
        super.setTimeline(timeline)
    }

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<out Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        sink.expectSong(offsetUs, songOf(mediaPeriodId))
        super.enable(configuration, formats, stream, positionUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun replaceStream(
        formats: Array<out Format>,
        stream: SampleStream,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        sink.expectSong(offsetUs, songOf(mediaPeriodId))
        super.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)
    }

    /** The song's URI (the key its analysis is remembered under), or null if unknown. */
    private fun songOf(id: MediaSource.MediaPeriodId): String? = try {
        val w = timeline.getPeriodByUid(id.periodUid, period).windowIndex
        timeline.getWindow(w, window).mediaItem.localConfiguration?.uri?.toString()
    } catch (e: RuntimeException) {  // not in the timeline (yet)
        null
    }
}
