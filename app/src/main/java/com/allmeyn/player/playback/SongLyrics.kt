package com.allmeyn.player.playback

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import android.util.Log
import com.allmeyn.player.library.ByteSource
import com.allmeyn.player.library.CueRef
import com.allmeyn.player.library.CueSheet
import com.allmeyn.player.library.Lyrics
import com.allmeyn.player.library.LyricsTags

/** Finds a song's lyrics: an .lrc file of the same name next to it, else its own tags. */
object SongLyrics {
    private const val TAG = "SongLyrics"

    /** Background thread; null if there are none. A CUE track has none of its own. */
    fun find(context: Context, uri: String): Lyrics? {
        if (uri.isEmpty() || CueRef.parse(uri) != null) return null
        val song = Uri.parse(uri)
        return nextTo(context, song) ?: tags(context, song)
    }

    private fun nextTo(context: Context, song: Uri): Lyrics? {
        // The storage provider's ids are paths ("primary:Music/Song.flac"), so its neighbour's is known.
        val id = try {
            DocumentsContract.getDocumentId(song)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val stem = id.substringBeforeLast('.', "").ifEmpty { return null }
        for (ext in listOf("lrc", "LRC")) {
            try {
                val bytes = context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(song, "$stem.$ext"))
                    ?.use { it.readBytes() } ?: continue
                if (bytes.size <= 1 shl 20) Lyrics.parse(CueSheet.decode(bytes))?.let { return it }
            } catch (e: Exception) {
                // no such file
            }
        }
        return null
    }

    private fun tags(context: Context, song: Uri): Lyrics? = try {
        context.contentResolver.openFileDescriptor(song, "r")?.use { pfd ->
            LyricsTags.read(object : ByteSource {
                override val size = pfd.statSize
                override fun read(pos: Long, count: Int): ByteArray {
                    val b = ByteArray(count.toLong().coerceIn(0, (size - pos).coerceAtLeast(0)).toInt())
                    var done = 0
                    while (done < b.size) {
                        val n = Os.pread(pfd.fileDescriptor, b, done, b.size - done, pos + done)
                        if (n <= 0) break
                        done += n
                    }
                    return if (done == b.size) b else b.copyOf(done)
                }
            })
        }
    } catch (e: Exception) {
        Log.w(TAG, "lyrics: ${e.message}")
        null
    }
}
