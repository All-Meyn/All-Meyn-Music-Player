package com.allmeyn.player.library

import com.allmeyn.player.dsp.ConvKind
import com.allmeyn.player.dsp.ConvolutionFilter
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.EqLibrary
import com.allmeyn.player.dsp.EqProfile
import com.allmeyn.player.dsp.GraphicEqParser
import com.allmeyn.player.dsp.SongSettings
import java.util.Locale

/**
 * Settings export / import: one text file with the Restoration Engine and EQ settings, the saved
 * EQs, what each output remembers, the playlists, the favorites and play history, and the engine
 * settings saved for songs and albums, to move between the Android and Windows apps
 * or keep as a backup (the user carries it: USB, email, their own cloud). Shared by both apps.
 *
 * Sections start with a line `@@name`; an app that doesn't know one skips it. Songs are kept as each song's title / artist / album
 * (the two apps find the same file under different paths) and matched to the library on import.
 * Not included: impulse-response WAVs (files of their own; a GraphicEQ convolution filter is
 * included), the library itself and the song analyses (both rebuilt from the music).
 */
object SettingsBackup {
    const val HEADER = "All-Meyn settings 1"

    /** A song, as found in any library. */
    data class SongRef(val title: String, val artist: String, val album: String)

    data class Contents(
        val dsp: DspParams?,
        val eqProfiles: List<EqProfile>,
        val outputEqs: String?,
        val playlists: List<Pair<String, List<SongRef>>>,
        /** [OutputEngineStore.exportText]. */
        val outputEngines: String? = null,
        val history: List<Pair<SongRef, SongRecord>> = emptyList(),
        val songSettings: List<Pair<SongRef, DspParams>> = emptyList(),
        /** By album ([LibraryIndex.albumKey]: its artist and title). */
        val albumSettings: List<Pair<String, DspParams>> = emptyList(),
    )

    fun encode(
        dsp: DspParams, eqProfiles: List<EqProfile>, outputEqs: String, playlists: List<Pair<String, List<SongRef>>>,
        outputEngines: String = "", history: List<Pair<SongRef, SongRecord>> = emptyList(),
        songSettings: List<Pair<SongRef, DspParams>> = emptyList(), albumSettings: List<Pair<String, DspParams>> = emptyList(),
    ): String =
        buildString {
            fun ref(s: SongRef) = clean(s.title) + '\t' + clean(s.artist) + '\t' + clean(s.album)

            append(HEADER).append('\n')
            append("@@dsp\n")
            for ((k, v) in dspFields(dsp)) append(k).append('=').append(escape(v)).append('\n')
            append("@@eq-profiles\n")
            append(escape(EqLibrary.encode(eqProfiles))).append('\n')
            append("@@output-eqs\n")
            append(escape(outputEqs)).append('\n')
            append("@@playlists\n")
            for ((name, songs) in playlists) {
                append("P\t").append(clean(name)).append('\n')
                for (s in songs) append("S\t").append(clean(s.title)).append('\t').append(clean(s.artist)).append('\t').append(clean(s.album)).append('\n')
            }
            append("@@output-engines\n")
            append(escape(outputEngines)).append('\n')
            append("@@history\n")
            for ((s, r) in history) append("H\t").append(ref(s)).append("\t${r.added}\t${r.favorite}\t${r.plays}\t${r.lastPlayed}\n")
            append("@@song-settings\n")
            for ((s, p) in songSettings) append("S\t").append(ref(s)).append('\t').append(SongSettings.toLine("x", p).substringAfter('\t')).append('\n')
            for ((a, p) in albumSettings) append("A\t").append(SongSettings.toLine(a, p)).append('\n')
        }

    /** Null if [text] isn't an All-Meyn settings file. */
    fun decode(text: String): Contents? {
        val lines = text.replace("\r", "").split('\n')
        if (lines.firstOrNull()?.trim() != HEADER) return null
        var section = ""
        val dsp = HashMap<String, String>()
        var eqText: String? = null
        var outputText: String? = null
        val playlists = ArrayList<Pair<String, MutableList<SongRef>>>()
        var engineText: String? = null
        val history = ArrayList<Pair<SongRef, SongRecord>>()
        val songs = ArrayList<Pair<SongRef, DspParams>>()
        val albums = ArrayList<Pair<String, DspParams>>()
        for (line in lines.drop(1)) {
            if (line.startsWith("@@")) { section = line.removePrefix("@@").trim(); continue }
            if (line.isEmpty()) continue
            when (section) {
                "dsp" -> if ('=' in line) dsp[line.substringBefore('=')] = unescape(line.substringAfter('='))
                "eq-profiles" -> eqText = unescape(line)
                "output-eqs" -> outputText = unescape(line)
                "output-engines" -> engineText = unescape(line)
                "history" -> {
                    val f = line.split('\t')
                    if (f[0] == "H" && f.size >= 8) history += SongRef(f[1], f[2], f[3]) to
                        SongRecord(f[4].toLongOrNull() ?: 0, f[5].toLongOrNull() ?: 0, f[6].toIntOrNull() ?: 0, f[7].toLongOrNull() ?: 0)
                }
                "song-settings" -> {
                    val f = line.split('\t')
                    if (f[0] == "S" && f.size >= 5) SongSettings.fromLine("x\t" + f[4])?.let { songs += SongRef(f[1], f[2], f[3]) to it.second }
                    if (f[0] == "A") SongSettings.fromLine(line.substring(2.coerceAtMost(line.length)))?.let { albums += it }
                }
                "playlists" -> {
                    val f = line.split('\t')
                    when {
                        f[0] == "P" && f.size >= 2 -> playlists += f[1] to ArrayList()
                        f[0] == "S" && f.size >= 4 && playlists.isNotEmpty() -> playlists.last().second += SongRef(f[1], f[2], f[3])
                    }
                }
            }
        }
        return Contents(
            dsp = if (dsp.isEmpty()) null else dspFrom(dsp),
            eqProfiles = eqText?.let { runCatching { EqLibrary.decode(it) }.getOrNull() }.orEmpty(),
            outputEqs = outputText,
            playlists = playlists,
            outputEngines = engineText,
            history = history, songSettings = songs, albumSettings = albums,
        )
    }

    /** A playlist's songs as references (songs not in [tracks] are left out). */
    fun refs(uris: List<String>, tracks: List<Track>): List<SongRef> {
        val byUri = tracks.associateBy { it.uri }
        return uris.mapNotNull { byUri[it]?.let { t -> SongRef(t.title, t.artist, t.album) } }
    }

    /**
     * The library's songs for [refs]: same title, artist and album (case and spacing ignored); if
     * none, same title and artist. Songs not found are left out.
     */
    fun match(refs: List<SongRef>, tracks: List<Track>): List<Track> = matchEach(refs, tracks).filterNotNull()

    /** The same, with null for a song not found. */
    fun matchEach(refs: List<SongRef>, tracks: List<Track>): List<Track?> {
        fun n(s: String) = s.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        val full = tracks.groupBy { Triple(n(it.title), n(it.artist), n(it.album)) }
        val loose = tracks.groupBy { n(it.title) to n(it.artist) }
        return refs.map { r ->
            full[Triple(n(r.title), n(r.artist), n(r.album))]?.firstOrNull() ?: loose[n(r.title) to n(r.artist)]?.firstOrNull()
        }
    }

    /**
     * Brings the favorites, history and saved song settings of [c] into this device, for the songs in
     * [tracks]: nothing here is lost (SongHistory.merge); the same songs' and albums' settings are
     * replaced. Returns what came in, for the screen ("" = nothing).
     */
    fun importLibrary(c: Contents, tracks: List<Track>, history: SongHistory): String {
        val songs = matchEach(c.history.map { it.first }, tracks)
        val records = HashMap<String, SongRecord>()
        c.history.forEachIndexed { i, (_, r) -> songs[i]?.let { t -> records[t.uri] = records[t.uri]?.let { SongHistory.merge(it, r) } ?: r } }
        history.import(records)
        val own = matchEach(c.songSettings.map { it.first }, tracks)
        val settings = c.songSettings.mapIndexedNotNull { i, (_, p) -> own[i]?.let { it.uri to p } }.toMap()
        SongSettings.import(settings, c.albumSettings.toMap())
        val favorites = records.values.count { it.favorite > 0 }
        val plays = records.values.count { it.plays > 0 }
        return listOfNotNull(
            "$favorites favorites".takeIf { favorites > 0 }, "the history of $plays played songs".takeIf { plays > 0 },
            "settings for ${settings.size + c.albumSettings.size} songs and albums".takeIf { settings.isNotEmpty() || c.albumSettings.isNotEmpty() },
        ).joinToString(", ")
    }

    /** The history of the songs in [tracks], and the settings saved for them, as [encode] takes them. */
    fun history(records: Map<String, SongRecord>, tracks: List<Track>): List<Pair<SongRef, SongRecord>> =
        tracks.mapNotNull { t -> records[t.uri]?.let { SongRef(t.title, t.artist, t.album) to it } }

    fun songSettings(saved: Map<String, DspParams>, tracks: List<Track>): List<Pair<SongRef, DspParams>> =
        tracks.mapNotNull { t -> saved[t.uri]?.let { SongRef(t.title, t.artist, t.album) to it } }

    // ---- the Restoration Engine and EQ settings: every saved field by name ----

    private fun dspFields(p: DspParams): List<Pair<String, String>> {
        fun f(v: Float) = String.format(Locale.ROOT, "%.3f", v)
        return listOf(
            "enabled" to p.enabled.toString(), "preGainDb" to f(p.preGainDb), "declipOn" to p.declipOn.toString(),
            "declipAuto" to p.declipAuto.toString(), "autoPerSong" to p.autoPerSong.toString(), "gentleRating" to p.gentleRating.toString(),
            "companderOn" to p.companderOn.toString(), "expansionPercent" to f(p.expansionPercent), "transitionDb" to f(p.transitionDb),
            "hfTransitionDb" to f(p.hfTransitionDb), "bassOn" to p.bassOn.toString(), "bassPercent" to f(p.bassPercent),
            "bassTransitionDb" to f(p.bassTransitionDb), "impactOn" to p.impactOn.toString(), "impactPercent" to f(p.impactPercent),
            "impactReleaseMs" to f(p.impactReleaseMs), "vocalOn" to p.vocalOn.toString(), "presencePercent" to f(p.presencePercent),
            "detailPercent" to f(p.detailPercent), "airPercent" to f(p.airPercent), "volumeDb" to f(p.volumeDb),
            "limiterOn" to p.limiterOn.toString(), "crossfeed" to p.crossfeed.toString(),
            "lowVolumeOn" to p.lowVolumeOn.toString(), "lowVolumePercent" to p.lowVolumePercent.toString(),
            "deepBassOn" to p.deepBassOn.toString(), "deepBassPercent" to p.deepBassPercent.toString(),
            "harshOn" to p.harshOn.toString(), "harshPercent" to p.harshPercent.toString(),
            "eqOn" to p.eqOn.toString(), "eq" to EqLibrary.encode(listOf(p.eq)),
            // A GraphicEQ convolution filter travels; an impulse response is a WAV of its own and doesn't.
            "convOn" to (p.convOn && p.conv.kind == ConvKind.GRAPHIC).toString(), "convGainDb" to f(p.convGainDb),
            "convKind" to (if (p.conv.kind == ConvKind.GRAPHIC) ConvKind.GRAPHIC else ConvKind.NONE).name,
            "convName" to (if (p.conv.kind == ConvKind.GRAPHIC) p.conv.name else ""),
            "convGraphic" to (if (p.conv.kind == ConvKind.GRAPHIC) GraphicEqParser.toText(p.conv.graphic) else ""),
        )
    }

    private fun dspFrom(m: Map<String, String>): DspParams {
        val d = DspParams()
        fun b(k: String, def: Boolean) = m[k]?.let { it == "true" } ?: def
        fun f(k: String, def: Float) = m[k]?.toFloatOrNull() ?: def
        val graphic = m["convGraphic"]?.takeIf { it.isNotBlank() }?.let { runCatching { GraphicEqParser.parse(it) }.getOrNull() }.orEmpty()
        return DspParams(
            enabled = b("enabled", d.enabled), preGainDb = f("preGainDb", d.preGainDb), declipOn = b("declipOn", d.declipOn),
            declipAuto = b("declipAuto", d.declipAuto), autoPerSong = b("autoPerSong", d.autoPerSong), gentleRating = b("gentleRating", d.gentleRating),
            companderOn = b("companderOn", d.companderOn), expansionPercent = f("expansionPercent", d.expansionPercent),
            transitionDb = f("transitionDb", d.transitionDb), hfTransitionDb = f("hfTransitionDb", d.hfTransitionDb),
            bassOn = b("bassOn", d.bassOn), bassPercent = f("bassPercent", d.bassPercent), bassTransitionDb = f("bassTransitionDb", d.bassTransitionDb),
            impactOn = b("impactOn", d.impactOn), impactPercent = f("impactPercent", d.impactPercent), impactReleaseMs = f("impactReleaseMs", d.impactReleaseMs),
            vocalOn = b("vocalOn", d.vocalOn), presencePercent = f("presencePercent", d.presencePercent), detailPercent = f("detailPercent", d.detailPercent),
            airPercent = f("airPercent", d.airPercent), volumeDb = f("volumeDb", d.volumeDb), limiterOn = b("limiterOn", d.limiterOn),
            deepBassOn = b("deepBassOn", d.deepBassOn), deepBassPercent = m["deepBassPercent"]?.toFloatOrNull() ?: d.deepBassPercent,
            harshOn = b("harshOn", d.harshOn), harshPercent = m["harshPercent"]?.toFloatOrNull() ?: d.harshPercent,
            crossfeed = m["crossfeed"]?.toIntOrNull() ?: d.crossfeed,
            lowVolumeOn = b("lowVolumeOn", d.lowVolumeOn), lowVolumePercent = m["lowVolumePercent"]?.toFloatOrNull() ?: d.lowVolumePercent,
            eqOn = b("eqOn", d.eqOn), eq = m["eq"]?.let { runCatching { EqLibrary.decode(it).firstOrNull() }.getOrNull() } ?: d.eq,
            convOn = b("convOn", false) && graphic.isNotEmpty(), convGainDb = f("convGainDb", d.convGainDb),
            conv = if (graphic.isNotEmpty()) ConvolutionFilter(ConvKind.GRAPHIC, m["convName"].orEmpty(), graphic = graphic) else ConvolutionFilter(),
        ).sanitized()
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "")
    private fun unescape(s: String) = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) { append(if (s[i + 1] == 'n') '\n' else s[i + 1]); i += 2 } else { append(c); i++ }
        }
    }
}
