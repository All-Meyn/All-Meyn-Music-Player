package com.allmeyn.player.library

/**
 * CUE sheets: a whole CD ripped to one file (FLAC, APE, WavPack, WAV) plus a .cue listing where
 * each track starts. Each TRACK becomes a library track of its own ([CueRef]: a stretch of the
 * file), with the sheet's titles and performers; FLAGS PRE marks a pre-emphasised disc. Only files
 * the sheet splits into two or more tracks are used (a sheet with one file per track adds nothing
 * the files' own tags don't). Pure: shared by both apps, unit-tested.
 */
object CueSheet {
    data class Sheet(
        val title: String,
        val performer: String,
        val year: Int,
        val disc: Int,
        val files: List<FileEntry>,
    )

    data class FileEntry(val name: String, val tracks: List<CueTrack>)

    data class CueTrack(
        val number: Int,
        val title: String,
        val performer: String,
        val startMs: Long,      // INDEX 01 (a pre-gap, INDEX 00, plays at the end of the track before)
        val preEmphasis: Boolean,
    )

    /** A sheet's text: UTF-8 (with or without a BOM) if it decodes as such, otherwise Windows-1252. */
    fun decode(bytes: ByteArray): String {
        val body = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) bytes.copyOfRange(3, bytes.size) else bytes
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(body)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            String(body, charset("windows-1252"))
        }
    }

    fun parse(text: String): Sheet {
        var title = ""
        var performer = ""
        var year = 0
        var disc = 0
        val files = ArrayList<Pair<String, MutableList<CueTrack>>>()
        var number = 0
        var tTitle = ""
        var tPerformer = ""
        var tPre = false
        var tStart = -1L
        var inTrack = false
        fun endTrack() {
            if (inTrack && tStart >= 0 && files.isNotEmpty()) files.last().second += CueTrack(number, tTitle, tPerformer, tStart, tPre)
            inTrack = false
        }
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val cmd = line.substringBefore(' ').uppercase()
            val rest = line.substringAfter(' ', "").trim()
            when (cmd) {
                "FILE" -> { endTrack(); files += quoted(rest.substringBeforeLast(' ').ifBlank { rest }) to ArrayList() }
                "TRACK" -> {
                    endTrack()
                    inTrack = true
                    number = rest.substringBefore(' ').toIntOrNull() ?: 0
                    tTitle = ""; tPerformer = ""; tPre = false; tStart = -1
                }
                "TITLE" -> if (inTrack) tTitle = quoted(rest) else title = quoted(rest)
                "PERFORMER" -> if (inTrack) tPerformer = quoted(rest) else performer = quoted(rest)
                "FLAGS" -> if (inTrack && rest.uppercase().split(' ').contains("PRE")) tPre = true
                "INDEX" -> if (inTrack) {
                    val parts = rest.split(Regex("\\s+"))
                    if (parts.size >= 2 && parts[0].toIntOrNull() == 1) tStart = msf(parts[1]) ?: tStart
                }
                "REM" -> {
                    val key = rest.substringBefore(' ').uppercase()
                    val value = quoted(rest.substringAfter(' ', ""))
                    when (key) {
                        "DATE" -> year = value.take(4).toIntOrNull() ?: year
                        "DISCNUMBER" -> disc = value.substringBefore('/').trim().toIntOrNull() ?: disc
                    }
                }
            }
        }
        endTrack()
        return Sheet(title, performer, year, disc, files.map { FileEntry(it.first, it.second.sortedBy { t -> t.startMs }) })
    }

    /**
     * [file]'s tracks from [sheet] (the FILE entry named like it), or null if the sheet doesn't split
     * it into two or more. Titles and performers come from the sheet, the rest from the file.
     */
    fun tracksFor(file: Track, sheet: Sheet): List<Track>? {
        val entry = sheet.files.firstOrNull { sameFile(it.name, file.fileName) } ?: return null
        if (entry.tracks.size < 2) return null
        return entry.tracks.mapIndexed { i, t ->
            val end = entry.tracks.getOrNull(i + 1)?.startMs ?: 0L
            val length = (if (end > 0) end else file.durationMs) - t.startMs
            file.copy(
                uri = CueRef(file.uri, t.number, t.startMs, end).uri,
                title = t.title.ifBlank { "Track ${t.number}" },
                artist = t.performer.ifBlank { sheet.performer.ifBlank { file.artist } },
                album = sheet.title.ifBlank { file.album },
                albumArtist = sheet.performer.ifBlank { file.albumArtist },
                trackNo = t.number,
                discNo = if (sheet.disc > 0) sheet.disc else file.discNo,
                year = if (sheet.year > 0) sheet.year else file.year,
                durationMs = length.coerceAtLeast(0),
                preEmphasis = t.preEmphasis || file.preEmphasis,
            )
        }
    }

    /** "Album.flac" names the file next to the sheet (case ignored; a sheet made for the WAV also finds the FLAC). */
    fun sameFile(cueName: String, fileName: String): Boolean {
        val n = cueName.replace('\\', '/').substringAfterLast('/')
        return n.equals(fileName, ignoreCase = true) ||
            n.substringBeforeLast('.').equals(fileName.substringBeforeLast('.'), ignoreCase = true)
    }

    private fun quoted(s: String): String {
        val t = s.trim()
        return if (t.length >= 2 && t.startsWith('"') && t.endsWith('"')) t.substring(1, t.length - 1) else t
    }

    /** mm:ss:ff (75 frames a second) to milliseconds. */
    private fun msf(s: String): Long? {
        val p = s.split(':')
        if (p.size != 3) return null
        val m = p[0].toLongOrNull() ?: return null
        val sec = p[1].toLongOrNull() ?: return null
        val f = p[2].toLongOrNull() ?: return null
        return (m * 60 + sec) * 1000 + f * 1000 / 75
    }
}
