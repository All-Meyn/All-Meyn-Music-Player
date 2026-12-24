package com.allmeyn.player.library

/**
 * Playlists in the M3U / M3U8 files other players use. Pure Kotlin, shared with the Windows app,
 * unit-tested. Paths rarely fit from one device to another, so songs are found by the end of their
 * path (the file's name and as many of its folders as agree), then by "Artist - Title".
 */
object M3u {
    /** [path] as written; [title] / [seconds] from its #EXTINF line ("" / 0 without one). */
    data class Entry(val path: String, val title: String = "", val seconds: Int = 0)
    /** [name] from a #PLAYLIST line, "" without one. */
    data class Content(val name: String, val entries: List<Entry>)

    fun parse(text: String): Content {
        var name = ""
        var info: Pair<String, Int>? = null
        val entries = ArrayList<Entry>()
        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> {}
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val body = line.substring(8)
                    // (attributes such as tvg-id="…" can follow the length)
                    info = body.substringAfter(',', "").trim() to (body.takeWhile { it.isDigit() }.toIntOrNull() ?: 0)
                }
                line.startsWith("#PLAYLIST:", ignoreCase = true) -> name = line.substring(10).trim()
                line.startsWith("#") -> {}
                else -> {
                    entries += Entry(line, info?.first.orEmpty(), info?.second ?: 0)
                    info = null
                }
            }
        }
        return Content(name, entries)
    }

    /** [pathOf] a song's file, as other players on this device know it. */
    fun write(name: String, tracks: List<Track>, pathOf: (Track) -> String): String = buildString {
        fun line(s: String) = s.replace(Regex("[\\r\\n]+"), " ").trim()
        append("#EXTM3U\n#PLAYLIST:").append(line(name)).append('\n')
        for (t in tracks) {
            append("#EXTINF:").append(t.durationMs / 1000).append(',')
            append(line(listOf(t.artist, t.title).filter { it.isNotBlank() }.joinToString(" - "))).append('\n')
            append(pathOf(t)).append('\n')
        }
    }

    /** The library's song for each entry, in order; null where there's none. */
    fun match(entries: List<Entry>, tracks: List<Track>): List<Track?> {
        val byFile = tracks.groupBy { key(it.fileName) }
        val byStem = tracks.groupBy { key(it.fileName.substringBeforeLast('.')) }
        val byTitle = tracks.groupBy { key(it.artist) + " - " + key(it.title) }
        return entries.map { e ->
            val parts = segments(e.path)
            val file = parts.lastOrNull().orEmpty()
            fun best(from: List<Track>?, folders: Int): Track? {
                val rated = from.orEmpty().map { it to agreeing(parts.dropLast(1), segments(it.folder)) }.filter { it.second >= folders }
                val most = rated.maxOfOrNull { it.second } ?: return null
                val same = rated.filter { it.second == most }.map { it.first }
                // The tracks of one CD image share its file; so can copies: the entry's title tells them apart.
                return same.firstOrNull { e.title.isNotEmpty() && (key(e.title) == key(it.artist) + " - " + key(it.title) || key(e.title) == key(it.title)) }
                    ?: same.firstOrNull { e.seconds > 0 && kotlin.math.abs(it.durationMs / 1000 - e.seconds) <= 2 } ?: same.first()
            }
            best(byFile[key(file)], 0)
                ?: best(byStem[key(file.substringBeforeLast('.'))], 1)  // converted since (.wav -> .flac), in a folder of that name
                ?: e.title.takeIf { it.isNotEmpty() }?.let { byTitle[key(it)]?.first() }
        }
    }

    /** How many folders agree, from the innermost outwards. */
    private fun agreeing(a: List<String>, b: List<String>): Int {
        var n = 0
        while (n < a.size && n < b.size && key(a[a.size - 1 - n]) == key(b[b.size - 1 - n])) n++
        return n
    }

    private fun segments(path: String): List<String> {
        val p = if (path.startsWith("file:", ignoreCase = true)) unescape(path.substring(5)) else path
        return p.split('/', '\\').filter { it.isNotEmpty() && it != "." && it != ".." }
    }

    /** "%20" -> " " in a file: address. */
    private fun unescape(s: String): String {
        if ('%' !in s) return s
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val hex = if (s[i] == '%' && i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) { out.write(hex); i += 3 } else {
                // (a character outside the first plane is two chars)
                val n = Character.charCount(s.codePointAt(i))
                out.write(s.substring(i, i + n).toByteArray()); i += n
            }
        }
        return out.toString("UTF-8")
    }

    /** Case, spacing and how an accent is written (Macs differ) don't matter. */
    private fun key(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC).trim().lowercase().replace(SPACES, " ")
    private val SPACES = Regex("\\s+")

    /** A file name for [name]: without what Windows or Android refuse. */
    fun fileName(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trimEnd('.').ifEmpty { "Playlist" } + ".m3u8"

    /** What happened, for the screen. */
    fun report(name: String, found: Int, all: Int): String = when {
        all == 0 -> "That file has no songs in it."
        found == 0 -> "None of its $all songs are in this library."
        found == all -> "Imported \"$name\": $all ${if (all == 1) "song" else "songs"}."
        else -> "Imported \"$name\": $found of $all songs. ${all - found} not in this library."
    }
}
