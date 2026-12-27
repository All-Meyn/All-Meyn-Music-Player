package com.allmeyn.player.library

import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.AllMeynApp
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.EqProfileStore
import com.allmeyn.player.dsp.SongSettings

/** Settings export / import on Android (the file format: SettingsBackup, shared with Windows). */
@UnstableApi
object SettingsTransfer {
    /** The settings file's text. Any thread. */
    fun export(app: AllMeynApp): String {
        val tracks = app.library.state.value.tracks
        return SettingsBackup.encode(
            DspSettings.live.unheld,
            EqProfileStore(app).load(),
            app.outputs.store.exportText(),
            app.playlists.state.value.map { it.name to SettingsBackup.refs(it.uris, tracks) },
            app.outputs.engines.exportText(),
            SettingsBackup.history(app.history.state.value, tracks),
            SettingsBackup.songSettings(SongSettings.songs(), tracks), SongSettings.albumsSaved().toList(),
        )
    }

    /**
     * Applies a settings file: the Restoration Engine and EQ settings, saved EQs (same names
     * replaced), what each output remembers (same outputs replaced), playlists (same names replaced), favorites
     * and history (merged), and settings saved for songs and albums; songs are matched in this library
     * by title / artist / album. Returns what happened, for the screen.
     */
    fun import(app: AllMeynApp, text: String): String {
        val c = SettingsBackup.decode(text) ?: return "That isn't an All-Meyn settings file."
        c.outputEngines?.let { app.outputs.engines.importText(it) }  // (first: the settings below are then the output in use's)
        val boost = app.outputs.current.value?.let { app.outputs.engines.boost(it.key) } ?: 0  // (the output's own, not in c.dsp)
        DspSettings.update(app) { (c.dsp ?: it).copy(boost = boost) }
        val eqs = EqProfileStore(app)
        c.eqProfiles.forEach { eqs.save(it) }
        c.outputEqs?.let { app.outputs.store.importText(it) }
        val tracks = app.library.state.value.tracks
        var found = 0
        var missing = 0
        for ((name, refs) in c.playlists) {
            val songs = SettingsBackup.match(refs, tracks)
            found += songs.size
            missing += refs.size - songs.size
            app.playlists.state.value.filter { it.name == name }.forEach { app.playlists.delete(it.id) }
            app.playlists.create(name, songs.map { it.uri })
        }
        val more = SettingsBackup.importLibrary(c, tracks, app.history)
        return "Imported the sound settings, ${c.eqProfiles.size} saved EQs and ${c.playlists.size} playlists" +
            (if (c.playlists.isNotEmpty()) " ($found songs found" + (if (missing > 0) ", $missing not in this library" else "") + ")" else "") + "." +
            (if (more.isNotEmpty()) " Also $more." else "")
    }
}
