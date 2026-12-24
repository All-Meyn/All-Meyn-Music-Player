package com.allmeyn.player.library

import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.AllMeynApp

/** Playlists to and from .m3u files on Android (the format: [M3u], shared with Windows). Background thread. */
@UnstableApi
object PlaylistTransfer {
    private const val MAX_BYTES = 8_000_000

    /** Makes a playlist of the songs of [file] that are in the library. Returns what happened, for the screen. */
    fun import(app: AllMeynApp, file: Uri): String {
        val bytes = runCatching { app.contentResolver.openInputStream(file)?.use { it.readBytes() } }.getOrNull()?.takeIf { it.size <= MAX_BYTES }
            ?: return "Couldn't read that file."
        val c = M3u.parse(CueSheet.decode(bytes))
        val songs = M3u.match(c.entries, app.library.state.value.tracks).filterNotNull()
        val name = c.name.ifEmpty { displayName(app, file).substringBeforeLast('.') }.ifEmpty { "Playlist" }
        if (songs.isNotEmpty()) app.playlists.create(name, songs.map { it.uri })
        return M3u.report(name, songs.size, c.entries.size)
    }

    fun export(app: AllMeynApp, playlist: Playlist, to: Uri): String {
        val songs = PlaylistOps.resolve(playlist, app.library.state.value.tracks.associateBy { it.uri }).first
        return runCatching {
            app.contentResolver.openOutputStream(to, "wt")!!.use { it.write(M3u.write(playlist.name, songs, ::path).toByteArray()) }
            "Saved \"${playlist.name}\"."
        }.getOrElse { "Couldn't save: ${it.message}" }
    }

    private fun displayName(app: AllMeynApp, file: Uri): String = runCatching {
        app.contentResolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull().orEmpty()

    /** "primary:Music/a.flac" -> "/storage/emulated/0/Music/a.flac"; a card's by its name. */
    private fun path(t: Track): String {
        val id = runCatching { DocumentsContract.getDocumentId(Uri.parse(t.fileUri)) }.getOrDefault("")
        val volume = id.substringBefore(':', "")
        return when {
            volume.isEmpty() -> "${t.folder}/${t.fileName}"
            volume == "primary" -> "/storage/emulated/0/${id.substringAfter(':')}"
            else -> "/storage/$volume/${id.substringAfter(':')}"
        }
    }
}
