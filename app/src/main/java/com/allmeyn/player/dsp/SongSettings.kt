package com.allmeyn.player.dsp

import com.allmeyn.player.library.SongHistory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.Executors

/**
 * Restoration Engine settings saved for one song or a whole album (`song_settings.tsv`). Such a song
 * plays with exactly these instead of the auto settings; a song's own win over its album's. Only the
 * engine's stages are kept: its on/off switch, Volume, the limiter, crossfeed and the EQs stay the
 * same for everything. Any thread. Shared with the Windows app; the rules are pure and unit-tested.
 */
object SongSettings {
    enum class Scope { SONG, ALBUM }

    private val _state = MutableStateFlow<Map<String, DspParams>>(emptyMap())
    val state: StateFlow<Map<String, DspParams>> = _state.asStateFlow()

    /** Bumped on every change, so the playback thread notices. */
    @Volatile var version = 0
        private set

    /** Each song's album (LibraryIndex.albumKey), from the library. */
    @Volatile var albums: Map<String, String> = emptyMap()
        set(value) { if (value != field) { field = value; version++ } }

    private var file: File? = null
    private val io by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "song-settings").apply { isDaemon = true } } }

    /** Reads what was saved; from then on changes are written to [file]. */
    @Synchronized
    fun init(file: File) {
        this.file = file
        val read = try {
            if (!file.isFile) emptyMap() else file.readLines().takeIf { it.firstOrNull() == HEADER }.orEmpty().drop(1).mapNotNull(::fromLine).toMap()
        } catch (e: Exception) {
            System.err.println("Couldn't read the song settings: $e")
            emptyMap()
        }
        _state.value = read
        version++
    }

    /** Which saved settings [song] plays with: its own, its album's, or none (null). */
    fun scopeOf(song: String): Scope? = when {
        song.isEmpty() -> null
        _state.value.containsKey(songKey(song)) -> Scope.SONG
        albums[song]?.let { _state.value.containsKey(albumKey(it)) } == true -> Scope.ALBUM
        else -> null
    }

    private fun keyOf(song: String, scope: Scope): String? = when (scope) {
        Scope.SONG -> songKey(song)
        Scope.ALBUM -> albums[song]?.let(::albumKey)
    }

    /** What [song] plays with when the settings for everything are [base]. */
    fun resolve(base: DspParams, song: String?): DspParams {
        if (song.isNullOrEmpty() || _state.value.isEmpty()) return base
        val own = scopeOf(song)?.let { keyOf(song, it) }?.let { _state.value[it] } ?: return base
        return base.withEngine(own).copy(autoPerSong = false, ownSettings = true)
    }

    fun save(song: String, scope: Scope, p: DspParams) {
        val key = song.takeIf { it.isNotEmpty() }?.let { keyOf(it, scope) } ?: return
        // (Gentle counts only under auto settings: kept as it was heard)
        val gentle = p.gentleRating && (p.autoPerSong || p.ownSettings)
        put(key, DspParams().withEngine(p.sanitized().copy(gentleRating = gentle)))
    }

    /** Back to the album's settings, if it has any, else to automatic. */
    fun remove(song: String) {
        put(keyOf(song, scopeOf(song) ?: return) ?: return, null)
    }

    /** What's saved for songs and for albums, by uri / album key (settings export). */
    fun songs(): Map<String, DspParams> = saved("s:")
    fun albumsSaved(): Map<String, DspParams> = saved("a:")
    private fun saved(kind: String) = _state.value.filterKeys { it.startsWith(kind) }.mapKeys { it.key.substring(2) }

    /** Settings import: replaces what's saved for the same songs and albums, keeps the rest. */
    fun import(songs: Map<String, DspParams>, albums: Map<String, DspParams>) {
        val new = songs.mapKeys { songKey(it.key) } + albums.mapKeys { albumKey(it.key) }
        if (new.isNotEmpty()) change { it + new }
    }

    /**
     * The settings screen changed what [song] plays with to [shown]. If it has saved settings, the
     * engine's part is saved there and the rest is for everything; returns the new settings for everything.
     */
    fun edit(global: DspParams, shown: DspParams, song: String): DspParams {
        val scope = scopeOf(song) ?: return shown
        save(song, scope, shown)
        return shown.withEngine(global).copy(autoPerSong = global.autoPerSong, ownSettings = false)
    }

    private fun put(key: String, p: DspParams?) = change { if (p == null) it - key else it + (key to p) }

    @Synchronized
    private fun change(edit: (Map<String, DspParams>) -> Map<String, DspParams>) {
        val old = _state.value
        val next = edit(old)
        if (next == old) return
        _state.value = next
        version++
        val f = file ?: return
        io.execute {
            if (next !== _state.value) return@execute  // (a newer one follows)
            try {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(next.entries.joinToString("\n", HEADER + "\n", "\n") { (k, v) -> toLine(k, v) })
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }  // (Windows won't rename over a file)
            } catch (e: Exception) {
                System.err.println("Couldn't save the song settings: $e")
            }
        }
    }

    /** Waits until changes are written (the app is closing; tests). */
    fun flush() { runCatching { io.submit {}.get() } }

    private fun songKey(song: String) = "s:$song"
    private fun albumKey(album: String) = "a:$album"

    const val HEADER = "allmeyn-song-settings\t1"

    internal fun toLine(key: String, p: DspParams): String = SongHistory.escape(key) + "\t" + listOf(
        "preGainDb" to p.preGainDb, "declipOn" to p.declipOn, "declipAuto" to p.declipAuto, "gentleRating" to p.gentleRating,
        "companderOn" to p.companderOn, "expansionPercent" to p.expansionPercent, "transitionDb" to p.transitionDb, "hfTransitionDb" to p.hfTransitionDb,
        "bassOn" to p.bassOn, "bassPercent" to p.bassPercent, "bassTransitionDb" to p.bassTransitionDb,
        "impactOn" to p.impactOn, "impactPercent" to p.impactPercent, "impactReleaseMs" to p.impactReleaseMs,
        "vocalOn" to p.vocalOn, "presencePercent" to p.presencePercent, "detailPercent" to p.detailPercent, "airPercent" to p.airPercent,
        "deepBassOn" to p.deepBassOn, "deepBassPercent" to p.deepBassPercent,
        "harshOn" to p.harshOn, "harshPercent" to p.harshPercent,
    ).joinToString(";") { (k, v) -> "$k=$v" }

    /** Values missing from the line (saved by an older version) are the defaults. */
    internal fun fromLine(line: String): Pair<String, DspParams>? {
        val tab = line.indexOf('\t')
        if (tab <= 0) return null
        val m = line.substring(tab + 1).split(';').mapNotNull { f -> f.indexOf('=').takeIf { it > 0 }?.let { f.substring(0, it) to f.substring(it + 1) } }.toMap()
        if (m.isEmpty()) return null
        val d = DspParams()
        fun b(k: String, v: Boolean) = m[k]?.toBooleanStrictOrNull() ?: v
        fun f(k: String, v: Float) = m[k]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: v
        return SongHistory.unescape(line.substring(0, tab)) to d.copy(
            preGainDb = f("preGainDb", d.preGainDb), declipOn = b("declipOn", d.declipOn), declipAuto = b("declipAuto", d.declipAuto),
            gentleRating = b("gentleRating", d.gentleRating),
            companderOn = b("companderOn", d.companderOn), expansionPercent = f("expansionPercent", d.expansionPercent),
            transitionDb = f("transitionDb", d.transitionDb), hfTransitionDb = f("hfTransitionDb", d.hfTransitionDb),
            bassOn = b("bassOn", d.bassOn), bassPercent = f("bassPercent", d.bassPercent), bassTransitionDb = f("bassTransitionDb", d.bassTransitionDb),
            impactOn = b("impactOn", d.impactOn), impactPercent = f("impactPercent", d.impactPercent), impactReleaseMs = f("impactReleaseMs", d.impactReleaseMs),
            vocalOn = b("vocalOn", d.vocalOn), presencePercent = f("presencePercent", d.presencePercent),
            detailPercent = f("detailPercent", d.detailPercent), airPercent = f("airPercent", d.airPercent),
            deepBassOn = b("deepBassOn", d.deepBassOn), deepBassPercent = f("deepBassPercent", d.deepBassPercent),
            harshOn = b("harshOn", d.harshOn), harshPercent = f("harshPercent", d.harshPercent),
        ).sanitized()
    }
}

/** The engine's stages from [o]; everything else (switch, Volume, limiter, crossfeed, EQs, held buttons) stays. */
fun DspParams.withEngine(o: DspParams): DspParams = copy(
    preGainDb = o.preGainDb, declipOn = o.declipOn, declipAuto = o.declipAuto, gentleRating = o.gentleRating,
    companderOn = o.companderOn, expansionPercent = o.expansionPercent, transitionDb = o.transitionDb, hfTransitionDb = o.hfTransitionDb,
    bassOn = o.bassOn, bassPercent = o.bassPercent, bassTransitionDb = o.bassTransitionDb,
    impactOn = o.impactOn, impactPercent = o.impactPercent, impactReleaseMs = o.impactReleaseMs,
    vocalOn = o.vocalOn, presencePercent = o.presencePercent, detailPercent = o.detailPercent, airPercent = o.airPercent,
    deepBassOn = o.deepBassOn, deepBassPercent = o.deepBassPercent,
    harshOn = o.harshOn, harshPercent = o.harshPercent,
)
