package com.allmeyn.player.library

/**
 * The queue as saved between runs: what each song needs to show and play (so it's back at once,
 * before the library has loaded), and the play order while shuffled. The song and position are kept
 * apart ([QueueKeeper][com.allmeyn.player.playback.QueueKeeper]): they change all the time, the list seldom.
 * Pure, unit-tested.
 */
data class SavedQueue(val songs: List<Track>, /** List indices in play order; null = not shuffled. */ val order: List<Int>?) {

    fun encode(): String = buildString {
        append(HEADER).append('\n')
        for (t in songs) {
            append("Q")
            for (v in listOf(t.uri, t.title, t.artist, t.album, t.albumArtist, t.art, "${t.trackNo}", "${t.discNo}", "${t.durationMs}")) append('\t').append(escape(v))
            append('\n')
        }
        order?.let { append("P\t").append(it.joinToString(",")).append('\n') }
    }

    companion object {
        const val HEADER = "allmeyn-android-queue\t1"

        /** Null if there's none, it's empty, or from another format. */
        fun decode(text: String): SavedQueue? {
            val lines = text.lineSequence().iterator()
            if (!lines.hasNext() || lines.next() != HEADER) return null
            val songs = mutableListOf<Track>()
            var order: List<Int>? = null
            for (line in lines) {
                val f = line.split('\t')
                if (f[0] == "Q" && f.size == 10 && f[1].isNotEmpty()) {
                    val v = f.drop(1).map(::unescape)
                    songs += song(v[0], v[1], v[2], v[3], v[4], v[5], v[6].toIntOrNull() ?: 0, v[7].toIntOrNull() ?: 0, v[8].toLongOrNull() ?: 0)
                } else if (f[0] == "P" && f.size == 2) order = f[1].split(',').mapNotNull { it.toIntOrNull() }
            }
            if (songs.isEmpty()) return null
            // (an order that doesn't fit the songs would crash the player: shuffled afresh instead)
            return SavedQueue(songs, order?.takeIf { o -> o.size == songs.size && o.toSet() == songs.indices.toSet() })
        }

        /** A song with only what the queue needs. */
        fun song(uri: String, title: String, artist: String, album: String, albumArtist: String, art: String, trackNo: Int, discNo: Int, durationMs: Long) = Track(
            uri = uri, root = "", folder = "", fileName = "", title = title, artist = artist, album = album, albumArtist = albumArtist,
            trackNo = trackNo, discNo = discNo, year = 0, durationMs = durationMs, format = "", sampleRate = 0, bits = 0, art = art, modified = 0, size = 0,
        )

        private fun escape(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

        private fun unescape(s: String): String {
            if ('\\' !in s) return s
            val out = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i++]
                if (c != '\\' || i == s.length) { out.append(c); continue }
                when (val e = s[i++]) { 't' -> out.append('\t'); 'n' -> out.append('\n'); 'r' -> out.append('\r'); else -> out.append(e) }
            }
            return out.toString()
        }
    }
}
