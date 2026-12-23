package com.allmeyn.player

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.audio.AllMeynRenderersFactory
import com.allmeyn.player.library.MusicLibrary
import com.allmeyn.player.library.PlaylistStore
import com.allmeyn.player.library.SongHistory
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.SongSettings
import com.allmeyn.player.playback.BluetoothCodecMonitor
import com.allmeyn.player.playback.LibraryAnalysis
import com.allmeyn.player.playback.SongAnalyses
import com.allmeyn.player.playback.OutputMonitor
import com.allmeyn.player.playback.ReplayGain
import com.allmeyn.player.playback.SleepTimer
import com.allmeyn.player.plugin.LevelMeterPlugin
import com.allmeyn.player.plugin.PluginHost
import com.allmeyn.player.usb.UsbAudioDriver
import com.allmeyn.player.usb.UsbDacManager
import java.io.File

@UnstableApi
class AllMeynApp : Application() {

    lateinit var usbDac: UsbDacManager
        private set

    /** The output in use, and the headphone EQ that follows it. */
    lateinit var outputs: OutputMonitor
        private set

    /** The Bluetooth codec in use (Now playing's Output line). */
    lateinit var bluetoothCodec: BluetoothCodecMonitor
        private set

    /** Custom USB audio driver; app-scoped so a running stream survives activity recreation. */
    val usbDriver by lazy { UsbAudioDriver(this) }

    /** Music library: folders the user picked, scanned and cached. */
    val library by lazy { MusicLibrary(this) { history.librarySeen(it) } }

    /** Favorites and play history (song_history.tsv). */
    val history by lazy { SongHistory(File(filesDir, "song_history.tsv")) }

    /** User playlists (playlists.json). */
    val playlists by lazy { PlaylistStore(this) }

    /** Example capture plugin. Register your own plugin here too. */
    val levelMeter = LevelMeterPlugin()

    override fun onCreate() {
        super.onCreate()
        ReplayGain.init(this)
        SleepTimer.clock = SystemClock::elapsedRealtime
        DspSettings.init(this)
        SongSettings.init(File(filesDir, "song_settings.tsv"))
        usbDac = UsbDacManager(this, AllMeynRenderersFactory.FLOAT_OUTPUT).also { it.start() }
        outputs = OutputMonitor(this, usbDriver).also { it.start() }
        bluetoothCodec = BluetoothCodecMonitor(this).also { it.start() }
        PluginHost.register(levelMeter)
        // Re-enable the USB driver now if it was left on and the DAC is already plugged in.
        usbDriver.maybeAutoEnable(UsbAudioDriver.ATTACH_SETTLE_MS)
        // Auto settings per song: the saved analyses are read now (each song's settings are there
        // from its first buffer), and the rest of the library is analysed while plugged in.
        Thread({ SongAnalyses.load(this) }, "SongAnalyses").apply { isDaemon = true }.start()
        LibraryAnalysis.schedule(this)
        // Plugged in at the battery's limit Android never calls it charging, so the job doesn't run.
        ContextCompat.registerReceiver(this, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = LibraryAnalysis.check(this@AllMeynApp)
        }, IntentFilter(Intent.ACTION_POWER_CONNECTED), ContextCompat.RECEIVER_NOT_EXPORTED)
        // PluginHost.register(YourPlugin())
    }
}
