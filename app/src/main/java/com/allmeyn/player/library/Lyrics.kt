package com.allmeyn.player.library

/**
 * A song's lyrics: timed lines ([synced]) or plain text. From an .lrc file next to the song, or the
 * song's own tags ([LyricsTags]). Pure Kotlin, shared with the Windows app, unit-tested.
 */
data class Lyrics(val lines: List<Line>, val synced: Boolean) {
    /** [ms] = when it's sung (0 in plain lyrics). An empty line is a pause. */
    data class Line(val ms: Long, val text: String)

    /** The line being sung at [positionMs]; -1 before the first one, and in plain lyrics. */
    fun lineAt(positionMs: Long): Int {
        if (!synced) return -1
        var lo = 0
        var hi = lines.size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (lines[mid].ms <= positionMs) lo = mid + 1 else hi = mid
        }
        return lo - 1
    }

    companion object {
        private val STAMP = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
        private val WORD_STAMP = Regex("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>")
        private val INFO = Regex("^\\[([a-zA-Z#]+):(.*)]$")

        /** LRC ("[01:23.45]text", several times per line, [offset:ms], word times ignored) or plain text; null if there's nothing. */
        fun parse(text: String): Lyrics? {
            val timed = ArrayList<Line>()
            val plain = ArrayList<String>()
            var offset = 0L
            for (raw in text.removePrefix("\uFEFF").lineSequence()) {
                val line = raw.trim()
                var at = 0
                val times = ArrayList<Long>()
                while (true) {
                    val m = STAMP.matchAt(line, at) ?: break
                    val (min, sec, frac) = m.destructured
                    times += min.toLong() * 60_000 + sec.toLong() * 1000 + if (frac.isEmpty()) 0 else frac.padEnd(3, '0').toLong()
                    at = m.range.last + 1
                    while (at < line.length && line[at] == ' ') at++
                }
                if (times.isNotEmpty()) {
                    val words = line.substring(at).replace(WORD_STAMP, "").replace(Regex(" {2,}"), " ").trim()
                    times.forEach { timed += Line(it, words) }
                    continue
                }
                val info = INFO.find(line)
                if (info != null) {
                    if (info.groupValues[1].equals("offset", ignoreCase = true)) offset = info.groupValues[2].trim().removePrefix("+").toLongOrNull() ?: 0
                    continue  // [ar:], [ti:], ...
                }
                plain += line
            }
            // (a positive offset means the words come sooner)
            if (timed.any { it.text.isNotEmpty() }) return Lyrics(timed.map { it.copy(ms = (it.ms - offset).coerceAtLeast(0)) }.sortedBy { it.ms }, synced = true)
            val body = plain.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
            return if (body.isEmpty()) null else Lyrics(body.map { Line(0, it) }, synced = false)
        }

        /** The best of what was found, in order of preference: the first timed one, else the first. */
        fun best(found: List<Lyrics>): Lyrics? = found.firstOrNull { it.synced } ?: found.firstOrNull()
    }
}

/** A file to read tags from. [read] may return fewer bytes at the end. */
interface ByteSource {
    val size: Long
    fun read(pos: Long, count: Int): ByteArray
}

/** Lyrics in a song's own tags: ID3 (MP3, DSF, DFF), FLAC, Ogg / Opus, MP4 and APEv2 (APE, WavPack). */
object LyricsTags {
    private const val MAX = 16 shl 20
    private val KEYS = setOf("lyrics", "syncedlyrics", "unsyncedlyrics", "unsynced lyrics", "unsyncedlyric")

    /** Damaged tags give what was read up to there, or nothing. */
    fun read(f: ByteSource): Lyrics? {
        val found = ArrayList<Lyrics>()
        try {
            val head = f.read(0, 28)
            when {
                head.size < 16 -> {}
                ascii(head, 0, 3) == "ID3" -> id3(f, 0, found)
                ascii(head, 0, 4) == "fLaC" -> flac(f, 4, found)
                ascii(head, 0, 4) == "OggS" -> ogg(f, found)
                ascii(head, 4, 4) == "ftyp" -> mp4(f, 0, f.size, 0, found)
                ascii(head, 0, 4) == "DSD " && head.size == 28 -> le64(head, 20).let { if (it > 0) id3(f, it, found) }
                ascii(head, 0, 4) == "FRM8" -> dff(f, found)
            }
            // (MP3s can end in an APE tag too)
            if (found.isEmpty()) ape(f, found)
        } catch (e: RuntimeException) {  // (sizes that make no sense)
            // damaged: what was found so far
        }
        return Lyrics.best(found)
    }

    // ---- ID3 -----------------------------------------------------------------------------------

    private fun id3(f: ByteSource, at: Long, found: MutableList<Lyrics>) {
        val h = f.read(at, 10)
        if (h.size < 10 || ascii(h, 0, 3) != "ID3") return
        val version = h[3].toInt()
        val size = synchsafe(h, 6)
        if (size !in 1..MAX || version !in 2..4) return
        var b = f.read(at + 10, size)
        val flags = h[5].toInt()
        if (flags and 0x80 != 0 && version < 4) b = deunsync(b)
        var p = 0
        if (flags and 0x40 != 0 && version > 2) p = if (version == 4) synchsafe(b, 0) else be32(b, 0) + 4
        val idLen = if (version == 2) 3 else 4
        val headLen = if (version == 2) 6 else 10
        while (p >= 0 && p + headLen <= b.size && b[p] != 0.toByte()) {
            val id = ascii(b, p, idLen)
            val n = when (version) {
                2 -> (u(b, 3 + p) shl 16) or (u(b, 4 + p) shl 8) or u(b, 5 + p)
                3 -> be32(b, p + 4)
                else -> synchsafe(b, p + 4)
            }
            val start = p + headLen
            if (n <= 0 || n > b.size - start) return
            if (id == "USLT" || id == "ULT" || id == "SYLT" || id == "SLT") {
                var data = b.copyOfRange(start, start + n)
                if (version == 4) {
                    val ff = u(b, p + 9)
                    if (ff and 0x0C != 0) { p = start + n; continue }  // compressed / encrypted
                    if (ff and 1 != 0) data = data.copyOfRange(4, data.size)
                    if (ff and 2 != 0) data = deunsync(data)
                }
                (if (id.startsWith("U")) uslt(data) else sylt(data))?.let { found += it }
            }
            p = start + n
        }
    }

    private fun uslt(d: ByteArray): Lyrics? {
        val afterName = end(d, 4, u(d, 0)).second
        return Lyrics.parse(string(d, afterName, d.size, u(d, 0)))
    }

    /** ID3's own timed lyrics (in ms; times in MPEG frames are skipped). */
    private fun sylt(d: ByteArray): Lyrics? {
        val enc = u(d, 0)
        if (d[4].toInt() != 2) return null
        var p = end(d, 6, enc).second
        val parts = ArrayList<Pair<Long, String>>()
        while (p < d.size) {
            val (stop, next) = end(d, p, enc)
            if (next + 4 > d.size) break
            parts += (be32(d, next).toLong() and 0xFFFFFFFFL) to string(d, p, stop, enc)
            p = next + 4
        }
        // Word by word: a line break starts a line. Else each part is one.
        val lines = ArrayList<Lyrics.Line>()
        val words = parts.any { (_, s) -> '\n' in s || '\r' in s }
        for ((ms, s) in parts) {
            val text = s.replace("\r", "\n")
            if (!words || lines.isEmpty() || text.startsWith("\n")) lines += Lyrics.Line(ms, text.trim('\n'))
            else lines[lines.lastIndex] = lines.last().let { it.copy(text = it.text + text.trim('\n')) }
        }
        return if (lines.any { it.text.isNotBlank() }) Lyrics(lines.map { it.copy(text = it.text.trim()) }.sortedBy { it.ms }, synced = true) else null
    }

    /** Where the string at [from] ends, and what follows its terminator. */
    private fun end(d: ByteArray, from: Int, enc: Int): Pair<Int, Int> {
        var i = from
        if (enc == 1 || enc == 2) {
            while (i + 1 < d.size) { if (d[i] == 0.toByte() && d[i + 1] == 0.toByte()) return i to i + 2; i += 2 }
        } else {
            while (i < d.size) { if (d[i] == 0.toByte()) return i to i + 1; i++ }
        }
        return d.size to d.size
    }

    private fun string(d: ByteArray, from: Int, to: Int, enc: Int): String {
        val set = when (enc) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
        return String(d, from, (to - from).coerceAtLeast(0), set).trimEnd('\u0000').removePrefix("\uFEFF")
    }

    private fun deunsync(b: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(b.size)
        var i = 0
        while (i < b.size) {
            out.write(b[i].toInt())
            if (b[i] == 0xFF.toByte() && i + 1 < b.size && b[i + 1] == 0.toByte()) i++
            i++
        }
        return out.toByteArray()
    }

    private fun dff(f: ByteSource, found: MutableList<Lyrics>) {
        var pos = 16L
        while (pos + 12 <= f.size) {
            val h = f.read(pos, 12)
            if (h.size < 12) return
            val len = be64(h, 4)
            if (len < 0 || len > f.size - pos - 12) return
            if (ascii(h, 0, 4) == "ID3 ") return id3(f, pos + 12, found)
            pos += 12 + len + (len and 1)
        }
    }

    // ---- Vorbis comments (FLAC, Ogg Vorbis, Opus) -----------------------------------------------

    private fun flac(f: ByteSource, from: Long, found: MutableList<Lyrics>) {
        var pos = from
        while (pos + 4 <= f.size) {
            val h = f.read(pos, 4)
            if (h.size < 4) return
            val len = (u(h, 1) shl 16) or (u(h, 2) shl 8) or u(h, 3)
            if (u(h, 0) and 0x7F == 4) return comments(f.read(pos + 4, len), 0, found)
            if (u(h, 0) and 0x80 != 0) return
            pos += 4 + len
        }
    }

    /** The second packet of the (first) stream holds the comments. */
    private fun ogg(f: ByteSource, found: MutableList<Lyrics>) {
        val packet = java.io.ByteArrayOutputStream()
        var pos = 0L
        var packets = 0
        var serial = -1
        while (pos + 27 <= f.size && packet.size() < MAX) {
            val h = f.read(pos, 27)
            if (h.size < 27 || ascii(h, 0, 4) != "OggS") return
            val table = f.read(pos + 27, u(h, 26))
            val body = table.sumOf { it.toInt() and 0xFF }
            val own = le32(h, 14)
            if (serial == -1) serial = own
            if (own == serial) {
                val data = f.read(pos + 27 + table.size, body)
                var p = 0
                for (seg in table) {
                    val n = seg.toInt() and 0xFF
                    if (packets == 1) packet.write(data, p, n)
                    p += n
                    if (n < 255 && ++packets == 2) {
                        val b = packet.toByteArray()
                        when {
                            b.size > 8 && ascii(b, 0, 8) == "OpusTags" -> comments(b, 8, found)
                            b.size > 7 && ascii(b, 1, 6) == "vorbis" -> comments(b, 7, found)
                        }
                        return
                    }
                }
            }
            pos += 27L + table.size + body
        }
    }

    private fun comments(b: ByteArray, from: Int, found: MutableList<Lyrics>) {
        var p = from + 4 + le32(b, from)
        val count = le32(b, p)
        p += 4
        repeat(count) {
            val n = le32(b, p)
            p += 4
            if (n < 0 || n > b.size - p) return
            var eq = p
            while (eq < p + n && b[eq] != '='.code.toByte()) eq++
            if (eq < p + n && ascii(b, p, eq - p).lowercase() in KEYS) Lyrics.parse(String(b, eq + 1, p + n - eq - 1, Charsets.UTF_8))?.let { found += it }
            p += n
        }
    }

    // ---- MP4 (moov.udta.meta.ilst.©lyr.data) and APEv2 -------------------------------------------

    private val MP4_PATH = listOf("moov", "udta", "meta", "ilst", "\u00a9lyr", "data")

    private fun mp4(f: ByteSource, from: Long, to: Long, depth: Int, found: MutableList<Lyrics>) {
        var pos = from
        while (pos + 8 <= to) {
            val h = f.read(pos, 16)
            if (h.size < 8) return
            var size = be32(h, 0).toLong() and 0xFFFFFFFFL
            var head = 8
            if (size == 1L && h.size == 16) { size = be64(h, 8); head = 16 }
            if (size == 0L) size = to - pos
            if (size < head || size > to - pos) return
            if (ascii(h, 4, 4) == MP4_PATH[depth]) {
                val inside = pos + head
                if (depth == MP4_PATH.lastIndex) {
                    val n = size - head - 8  // (type, locale)
                    if (n in 1..MAX) Lyrics.parse(String(f.read(inside + 8, n.toInt()), Charsets.UTF_8))?.let { found += it }
                    return
                }
                // "meta" has a version and flags before its atoms (not in old QuickTime files).
                val skip = if (depth == 2 && f.read(inside, 8).let { it.size == 8 && ascii(it, 4, 4) != "hdlr" }) 4 else 0
                mp4(f, inside + skip, pos + size, depth + 1, found)
                if (found.isNotEmpty()) return
            }
            pos += size
        }
    }

    private fun ape(f: ByteSource, found: MutableList<Lyrics>) {
        if (f.size < 32) return
        val n = minOf(f.size, ApeTag.FOOTER_SEARCH.toLong()).toInt()
        val (size, after) = ApeTag.locate(f.read(f.size - n, n)) ?: return
        if (size > MAX || size > f.size - after) return
        val text = ApeTag.parse(f.read(f.size - after - size, size)).text
        KEYS.forEach { k -> text[k]?.let { Lyrics.parse(it) }?.let { found += it } }
    }

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun ascii(b: ByteArray, at: Int, n: Int) = if (at + n > b.size) "" else String(b, at, n, Charsets.ISO_8859_1)
    private fun be32(b: ByteArray, i: Int) = (u(b, i) shl 24) or (u(b, i + 1) shl 16) or (u(b, i + 2) shl 8) or u(b, i + 3)
    private fun le32(b: ByteArray, i: Int) = (u(b, i + 3) shl 24) or (u(b, i + 2) shl 16) or (u(b, i + 1) shl 8) or u(b, i)
    private fun be64(b: ByteArray, i: Int) = (be32(b, i).toLong() shl 32) or (be32(b, i + 4).toLong() and 0xFFFFFFFFL)
    private fun le64(b: ByteArray, i: Int) = (le32(b, i + 4).toLong() shl 32) or (le32(b, i).toLong() and 0xFFFFFFFFL)
    private fun synchsafe(b: ByteArray, i: Int) = (u(b, i) and 0x7F shl 21) or (u(b, i + 1) and 0x7F shl 14) or (u(b, i + 2) and 0x7F shl 7) or (u(b, i + 3) and 0x7F)
}
