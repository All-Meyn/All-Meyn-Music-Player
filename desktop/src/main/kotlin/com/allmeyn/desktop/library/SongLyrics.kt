package com.allmeyn.desktop.library

import com.allmeyn.player.library.ByteSource
import com.allmeyn.player.library.CueRef
import com.allmeyn.player.library.CueSheet
import com.allmeyn.player.library.Lyrics
import com.allmeyn.player.library.LyricsTags
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Finds a song's lyrics: an .lrc file of the same name next to it, else its own tags (as on Android). */
object SongLyrics {
    /** Off the UI thread; null if there are none. A CUE track has none of its own. */
    fun find(path: String): Lyrics? {
        if (path.isEmpty() || CueRef.parse(path) != null) return null
        val song = File(path)
        return try {
            val lrc = File(song.parentFile, song.nameWithoutExtension + ".lrc")
            lrc.takeIf { it.isFile && it.length() <= 1 shl 20 }?.readBytes()?.let { Lyrics.parse(CueSheet.decode(it)) } ?: tags(song)
        } catch (e: IOException) {
            null
        }
    }

    private fun tags(song: File): Lyrics? = RandomAccessFile(song, "r").use { f ->
        LyricsTags.read(object : ByteSource {
            override val size = f.length()
            override fun read(pos: Long, count: Int): ByteArray {
                val b = ByteArray(count.toLong().coerceIn(0, (size - pos).coerceAtLeast(0)).toInt())
                f.seek(pos)
                f.readFully(b)
                return b
            }
        })
    }
}
