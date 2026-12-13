package com.allmeyn.player

import android.app.Application
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.audio.AllMeynRenderersFactory
import com.allmeyn.player.library.MusicLibrary
import com.allmeyn.player.library.PlaylistStore
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.SongAnalysis
import com.allmeyn.player.playback.LibraryAnalysis
import com.allmeyn.player.playback.OutputMonitor
import com.allmeyn.player.playback.ReplayGain
import com.allmeyn.player.plugin.LevelMeterPlugin
import com.allmeyn.player.plugin.PluginHost
import com.allmeyn.player.usb.UsbAudioDriver
import com.allmeyn.player.usb.UsbDacManager

@UnstableApi
class AllMeynApp : Application() {

    lateinit var usbDac: UsbDacManager
        private set

    /** The output in use, and the headphone EQ that follows it. */
    lateinit var outputs: OutputMonitor
        private set

    /** Custom USB audio driver; app-scoped so a running stream survives activity recreation. */
    val usbDriver by lazy { UsbAudioDriver(this) }

    /** Music library: folders the user picked, scanned and cached. */
    val library by lazy { MusicLibrary(this) }

    /** User playlists (playlists.json). */
    val playlists by lazy { PlaylistStore(this) }

    /** Example capture plugin. Register your own plugin here too. */
    val levelMeter = LevelMeterPlugin()

    override fun onCreate() {
        super.onCreate()
        ReplayGain.init(this)
        DspSettings.init(this)
        usbDac = UsbDacManager(this, AllMeynRenderersFactory.FLOAT_OUTPUT).also { it.start() }
        outputs = OutputMonitor(this, usbDriver).also { it.start() }
        PluginHost.register(levelMeter)
        // Re-enable the USB driver now if it was left on and the DAC is already plugged in.
        usbDriver.maybeAutoEnable(UsbAudioDriver.ATTACH_SETTLE_MS)
        // Auto settings per song: the whole library is analysed while charging, again after the
        // Restoration Engine's sound changes (its measurements belong to the settings).
        LibraryAnalysis.schedule(this)
        DspSettings.addListener { old, new ->
            if (new.autoPerSong && SongAnalysis.settingsKey(old, false) != SongAnalysis.settingsKey(new, false)) LibraryAnalysis.schedule(this)
        }
        // PluginHost.register(YourPlugin())
    }
}
