package com.allmeyn.player.playback

import android.app.PendingIntent
import android.content.Intent
import com.allmeyn.player.ui.ACTION_OPEN_NOW_PLAYING
import com.allmeyn.player.ui.MainActivity
import android.content.SharedPreferences
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.allmeyn.player.AllMeynApp
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.allmeyn.player.audio.AllMeynRenderersFactory
import com.allmeyn.player.decode.DecodeRegistry
import com.allmeyn.player.decode.DsdPcm
import com.allmeyn.player.decode.DecodingDataSource
import com.allmeyn.player.decode.DsdOutput
import androidx.media3.common.Format
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.allmeyn.player.dsp.AirSource
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.SongSettings
import com.allmeyn.player.library.PlayCounter
import com.allmeyn.player.library.SongHistory
import com.allmeyn.player.usb.UsbAudioDriver
import com.allmeyn.player.widget.NowPlayingWidget
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Owns the player so music keeps playing in the background with a media notification, and
 * offers the library to other apps (Android Auto, a car's screen, Wear, assistants: [LibraryBrowser]).
 */
@UnstableApi
class PlaybackService : MediaLibraryService() {

    private companion object {
        /** Settings and ReplayGain changes are analysed for once they've settled (slider drags). */
        const val SETTLE_MS = 2_000L
    }

    private var session: MediaLibrarySession? = null
    private var browser: LibraryBrowser? = null
    private var dacVolumePlayer: DacVolumePlayer? = null
    private var driverListener: UsbAudioDriver.Listener? = null
    private var queueKeeper: QueueKeeper? = null
    private val scope = MainScope()

    @androidx.annotation.OptIn(androidx.media3.common.util.ExperimentalApi::class)  // (dynamic scheduling off)
    override fun onCreate() {
        super.onCreate()
        val app = application as AllMeynApp
        val driver = app.usbDriver
        val player = ExoPlayer.Builder(this, AllMeynRenderersFactory(this, app.usbDac, driver))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(!driver.isActive)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // Media3 1.11 sleeps for up to half the output's buffer by default. The USB driver's holds
            // only 250 ms, and the meters follow this loop: keep the steady ~10 ms one.
            .experimentalSetDynamicSchedulingEnabled(false)
            // DSF/DFF/APE/WavPack are decoded natively and fed to Media3 as WAV; DSD goes out as
            // native DSD or DoP while the USB driver is on, otherwise as PCM.
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    DecodingDataSource.Factory(this, DefaultDataSource.Factory(this)) {
                        // With the DSP on, DSD is decoded to PCM so the DSP can process it.
                        val dsp = DspSettings.live.processes
                        DsdOutput(
                            dop = driver.supportsDop && !dsp,
                            nativeMaxRate = if (dsp) 0 else driver.nativeDsdMaxRate,
                            // ReplayGain only for Android output, never through the bit-perfect driver.
                            replayGain = if (driver.isActive) ReplayGain.Mode.OFF else ReplayGain.liveMode,
                        )
                    },
                ),
            )
            .build()
        // Keeps "Play next" next while shuffle is on (Media3's default scatters added songs).
        player.setShuffleOrder(QueueShuffleOrder())

        // Volume keys / system volume slider drive the DAC's hardware volume while the driver is on.
        val sessionPlayer = DacVolumePlayer(player, driver)
        dacVolumePlayer = sessionPlayer
        val browser = LibraryBrowser(app).also { this.browser = it }
        session = MediaLibrarySession.Builder(this, sessionPlayer, browser)
            // Tapping the media notification (or the lock screen player) opens the app on Now playing.
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java)
                        .setAction(ACTION_OPEN_NOW_PLAYING)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()

        // The queue from last time comes back, paused; from then on it's saved as it changes.
        queueKeeper = QueueKeeper(this, player).also { it.restore() }
        watchSleepTimer(player, driver)
        countPlays(player, app.history)

        val listener = object : UsbAudioDriver.Listener {
            // Taking the DAC from Android looks like a headphone unplug ("audio becoming noisy"),
            // which would auto-pause playback. Ignore it while our driver owns the DAC.
            override fun beforeTakeover() = player.setHandleAudioBecomingNoisy(false)

            override fun onDriverStateChanged(active: Boolean, reason: UsbAudioDriver.Reason) {
                player.setHandleAudioBecomingNoisy(!active)
                // The user switched the driver off: don't grab the DAC back for this song.
                if (reason == UsbAudioDriver.Reason.DISABLED) autoEnabledFor = player.currentMediaItem?.localConfiguration?.uri
                // Unplugged mid-song: pause like a headphone unplug instead of jumping to the speaker.
                if (reason == UsbAudioDriver.Reason.DISCONNECTED) player.pause()
                if (player.mediaItemCount == 0 || reason == UsbAudioDriver.Reason.FAILED) return
                val uri = player.currentMediaItem?.localConfiguration?.uri
                val isDsd = uri != null && (DecodeRegistry.isDsd(uri) || looksLikeDsd(uri))
                // Native DSD on/off only matters for DSD; leave other songs alone.
                if (reason == UsbAudioDriver.Reason.DSD_MODE_CHANGED && !isDsd) {
                    DecodeRegistry.resetModes()
                    return
                }
                // Songs our decoders turned into PCM with ReplayGain baked in must be decoded afresh
                // too, so the driver gets them untouched (and Android output gets the gain back).
                val gainBaked = uri != null && ReplayGain.liveMode != ReplayGain.Mode.OFF && isDecodedByUs(uri)
                if (isDsd || gainBaked) {
                    // DSD must switch between native / DoP / PCM: reload so the file is decoded afresh.
                    reloadInPlace(player)
                } else {
                    // Seeking in place rebuilds the audio output, which then picks the new route.
                    player.seekTo(player.currentPosition)
                }
            }
        }
        driver.addListener(listener)
        driverListener = listener

        // DSP switched on/off while DSD plays: re-open it as PCM (DSP on) or native DSD / DoP (off).
        // Song analysis: the playing song (for next time) and the next one, re-checked when the
        // song, the queue, the settings (after they've settled) or ReplayGain change.
        val scanner = SongScanner(this).also { this.scanner = it }
        val scan = Runnable { scanner.request(songsToAnalyse(player)) }
        scanRunnable = scan
        fun scheduleScan(delayMs: Long) {
            mainHandler.removeCallbacks(scan)
            mainHandler.postDelayed(scan, delayMs)
        }

        val dspListener: (DspParams, DspParams) -> Unit = { old, new ->
            if (old.processes != new.processes) mainHandler.post {
                val uri = player.currentMediaItem?.localConfiguration?.uri
                if (uri != null && (DecodeRegistry.isDsd(uri) || looksLikeDsd(uri))) reloadInPlace(player)
                else DecodeRegistry.resetModes()
            }
            if (old.unheld != new.unheld) mainHandler.post { scheduleScan(SETTLE_MS) }
        }
        DspSettings.addListener(dspListener)
        scope.launch { SongSettings.state.drop(1).collect { scheduleScan(SETTLE_MS) } }  // (its limiter level)
        this.dspListener = dspListener

        // Each song's codec and bitrate as it starts decoding: tells Air whether it's lossy and
        // roughly where the encoder cut the treble.
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) = AirSource.set(format)
        })

        // The home-screen widget follows the song and play state.
        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                    )
                ) showOnWidget(p)
            }
        })
        showOnWidget(player)

        // DSD only plays as DSD through the driver: turn it on when a DSD song starts.
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                maybeEnableDriverForDsd(player, driver)
                scheduleScan(0)
            }
            override fun onTimelineChanged(timeline: Timeline, reason: Int) = scheduleScan(0)
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = scheduleScan(0)
            override fun onRepeatModeChanged(repeatMode: Int) = scheduleScan(0)
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = maybeEnableDriverForDsd(player, driver)
            // A new song's tracks (and tags) are known: update the ReplayGain label.
            override fun onTracksChanged(tracks: Tracks) = updateReplayGainLabel(player)
        })
        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == ReplayGain.KEY) {
                onReplayGainModeChanged(player, driver)
                scheduleScan(SETTLE_MS)
            }
        }
        ReplayGain.prefs(this).registerOnSharedPreferenceChangeListener(prefListener)
        replayGainPrefListener = prefListener
        // DSD as PCM: a new low-pass or gain re-opens a DSD song now (the decoder bakes both in).
        val dsdListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            val uri = player.currentMediaItem?.localConfiguration?.uri
            if (uri != null && (DecodeRegistry.isDsd(uri) || looksLikeDsd(uri))) reloadInPlace(player)
        }
        DsdPcm.prefs(this).registerOnSharedPreferenceChangeListener(dsdListener)
        dsdPrefListener = dsdListener
    }

    // ---- ReplayGain -------------------------------------------------------------------------
    // The gain itself is applied to the samples (CaptureAudioSink / DecodingDataSource), exactly
    // from each song's first sample and only for Android output. Here: the UI label, and
    // re-opening a song whose decoded samples must change.

    private var replayGainPrefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var dsdPrefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun onReplayGainModeChanged(player: ExoPlayer, driver: UsbAudioDriver) {
        val uri = player.currentMediaItem?.localConfiguration?.uri
        // Our decoders bake the gain into the samples: re-open the song so it changes now.
        // Media3-decoded songs pick the new mode up with their next buffer.
        if (uri != null && !driver.isActive && isDecodedByUs(uri)) reloadInPlace(player)
        updateReplayGainLabel(player)
    }

    private fun updateReplayGainLabel(player: ExoPlayer) {
        val mode = ReplayGain.liveMode
        val uri = player.currentMediaItem?.localConfiguration?.uri
        if (mode == ReplayGain.Mode.OFF || uri == null) {
            ReplayGain.applied = null
            return
        }
        val format = player.currentTracks.groups
            .firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
        val gains = ReplayGain.decodedGains[uri.toString()] ?: ReplayGain.fromMetadata(format?.metadata)
        // No tags: from the song's measured loudness, once it's analysed.
        val measured = gains.isEmpty
        val db = if (measured) ReplayGain.measuredDb(uri.toString(), mode) else ReplayGain.pick(gains, mode)
        ReplayGain.applied = if (db == null) "no ReplayGain tag · measured once the song is analysed" else
            "%+.1f dB (%s%s)".format(db, mode.name.lowercase(), if (measured) ", measured" else "") + if (db > 0) " · capped at 0 dB" else ""
    }

    /** APE / WavPack / DSF / DFF: decoded by us, so their PCM (and ReplayGain) comes from DecodingDataSource. */
    private fun isDecodedByUs(uri: Uri): Boolean {
        val ext = uri.toString().substringAfterLast('.', "").lowercase()
        return ext in setOf("ape", "wv", "dsf", "dff") || DecodeRegistry.isDsd(uri)
    }

    /** Recently / Most played: a song counts once it has been heard for a while ([PlayCounter]). */
    private fun countPlays(player: ExoPlayer, history: SongHistory) {
        val counter = PlayCounter()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // (a queue edit or a reload of the same song isn't a new start)
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) counter.start(mediaItem?.mediaId.orEmpty())
            }
        })
        scope.launch {
            var last = SystemClock.elapsedRealtime()
            while (true) {
                delay(1_000)
                val time = SystemClock.elapsedRealtime()
                val id = player.currentMediaItem?.mediaId.orEmpty()
                if (player.isPlaying && counter.heard(id, player.duration.coerceAtLeast(0), time - last)) history.played(id)
                last = time
            }
        }
    }

    // ---- Sleep timer ------------------------------------------------------------------------

    private fun watchSleepTimer(player: ExoPlayer, driver: UsbAudioDriver) {
        scope.launch {
            SleepTimer.state.collectLatest { sleep ->
                player.pauseAtEndOfMediaItems = sleep != null && sleep.endAt == null
                player.volume = 1f
                if (sleep?.endAt == null) return@collectLatest
                while (true) {
                    val left = SleepTimer.remainingMs(sleep) ?: break
                    when (SleepTimer.step(left)) {
                        SleepTimer.Step.WAIT -> delay(minOf(left - SleepTimer.FADE_MS, 1_000L).coerceAtLeast(1))
                        SleepTimer.Step.FADE -> {
                            // Not through the bit-perfect driver: its samples are never scaled.
                            if (!driver.isActive) player.volume = left / SleepTimer.FADE_MS.toFloat()
                            delay(100)
                        }
                        SleepTimer.Step.PAUSE -> { player.pause(); SleepTimer.cancel(); break }
                        SleepTimer.Step.OVER -> { SleepTimer.cancel(); break }
                    }
                }
            }
        }
        // "End of this song": done once it has paused there (or the queue ended).
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) SleepTimer.cancel()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && SleepTimer.state.value?.endAt == null) SleepTimer.cancel()
            }
        })
    }

    /** The song the driver was last turned on for (or tried): don't retry the same one. */
    private var autoEnabledFor: Uri? = null

    /**
     * When a DSD song is about to play and the driver is off, turns it on (only if the DAC is
     * attached and permission was already given: never prompts). Playback pauses while the DAC is
     * taken over; the driver listener then re-opens the song as native DSD / DoP, and it resumes.
     */
    private fun maybeEnableDriverForDsd(player: ExoPlayer, driver: UsbAudioDriver) {
        if (!player.playWhenReady || !driver.autoEnableForDsd || driver.isActive) return
        val uri = player.currentMediaItem?.localConfiguration?.uri ?: return
        if (!(DecodeRegistry.isDsd(uri) || looksLikeDsd(uri)) || uri == autoEnabledFor) return
        if (!driver.canEnableWithoutPrompt()) return
        autoEnabledFor = uri
        player.pause()
        driver.enable { player.play() } // resumes on success, or as PCM if the driver failed
    }

    /** DSF/DFF by name (SAF document URIs end in the encoded file name). */
    private fun looksLikeDsd(uri: Uri): Boolean {
        val s = uri.toString().lowercase()
        return s.endsWith(".dsf") || s.endsWith(".dff")
    }

    /** Re-prepares the playlist at the same item and position (keeps play/pause state). */
    private fun reloadInPlace(player: ExoPlayer) {
        DecodeRegistry.resetModes()
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
        val index = player.currentMediaItemIndex
        val position = player.currentPosition
        player.setMediaItems(items, index, position)
        player.prepare()
    }

    private fun showOnWidget(p: Player, active: Boolean = p.mediaItemCount > 0) {
        val m = p.mediaMetadata
        NowPlayingWidget.show(
            this,
            NowPlayingWidget.State(
                title = m.title?.toString().orEmpty(), artist = (m.artist ?: m.albumArtist)?.toString().orEmpty(),
                art = m.artworkUri?.takeIf { it.scheme == "file" }?.path.orEmpty(),
                playing = active && p.isPlaying, active = active,
            ),
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    private var dspListener: ((DspParams, DspParams) -> Unit)? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var scanner: SongScanner? = null
    private var scanRunnable: Runnable? = null

    /** The playing song, then the next one in the queue (URIs). */
    private fun songsToAnalyse(player: Player): List<String> = listOfNotNull(
        player.currentMediaItem?.localConfiguration?.uri?.toString(),
        player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { player.getMediaItemAt(it).localConfiguration?.uri?.toString() },
    )

    override fun onDestroy() {
        scope.cancel()
        SleepTimer.cancel()
        queueKeeper?.close()
        queueKeeper = null
        scanRunnable?.let { mainHandler.removeCallbacks(it) }
        scanner?.shutdown()
        scanner = null
        dspListener?.let { DspSettings.removeListener(it) }
        replayGainPrefListener?.let { ReplayGain.prefs(this).unregisterOnSharedPreferenceChangeListener(it) }
        dsdPrefListener?.let { DsdPcm.prefs(this).unregisterOnSharedPreferenceChangeListener(it) }
        val driver = (application as AllMeynApp).usbDriver
        driverListener?.let { driver.removeListener(it) }
        dacVolumePlayer?.detachFromDriver()
        // The player is going: the widget keeps the song, and its play button opens the app.
        session?.player?.let { showOnWidget(it, active = false) }
        session?.run {
            player.release()
            release()
        }
        session = null
        browser?.release()
        browser = null
        super.onDestroy()
    }
}
