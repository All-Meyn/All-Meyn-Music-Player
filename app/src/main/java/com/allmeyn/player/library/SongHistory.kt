package com.allmeyn.player.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.Executors

/** The lists that fill themselves, at the top of Playlists. [id] is saved in screen stacks: don't rename. */
enum class SmartList(val id: String, val title: String, val empty: String) {
    FAVORITES("favorites", "Favorites", "No favorites yet. Add a song from Now playing or a song's menu."),
    RECENTLY_ADDED("added", "Recently added", "Nothing added yet."),
    RECENTLY_PLAYED("played", "Recently played", "Nothing played yet. A song counts after 30 seconds."),
    MOST_PLAYED("most", "Most played", "Nothing played yet. A song counts after 30 seconds."),
}

/** What's remembered about one song (times in epoch ms; 0 = never). */
data class SongRecord(val added: Long = 0, val favorite: Long = 0, val plays: Int = 0, val lastPlayed: Long = 0)

/**
 * Favorites, when songs came into the library, and how often and when they were played: one file
 * (`song_history.tsv`), kept on this device only. A song that leaves the library keeps its record,
 * in case it returns. Written in the background, in one step (temporary file + rename). Any
 * thread. Pure Kotlin, shared with the Windows app, unit-tested.
 */
class SongHistory(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "song-history").apply { isDaemon = true } }
    private val _state = MutableStateFlow(load())
    val state: StateFlow<Map<String, SongRecord>> = _state.asStateFlow()

    fun isFavorite(uri: String): Boolean = (_state.value[uri]?.favorite ?: 0) > 0

    fun setFavorite(uri: String, on: Boolean) = update(uri) { it.copy(favorite = if (on) now() else 0) }

    fun played(uri: String) = update(uri) { it.copy(plays = it.plays + 1, lastPlayed = now()) }

    /**
     * The library after a scan: songs seen for the first time were added now. On the very first
     * run they all are, so their files' own dates are used instead.
     */
    @Synchronized
    fun librarySeen(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val old = _state.value
        val first = old.values.none { it.added > 0 }
        val time = now()
        val new = tracks.filter { (old[it.uri]?.added ?: 0) == 0L }
        if (new.isEmpty()) return
        save(old + new.associate { t -> t.uri to (old[t.uri] ?: SongRecord()).copy(added = if (first) t.modified.coerceIn(1, time) else time) })
    }

    /** Another device's records (settings import), merged into these. */
    @Synchronized
    fun import(records: Map<String, SongRecord>) {
        if (records.isEmpty()) return
        val old = _state.value
        save(old + records.mapValues { (u, r) -> old[u]?.let { merge(it, r) } ?: r })
    }

    @Synchronized
    private fun update(uri: String, change: (SongRecord) -> SongRecord) {
        if (uri.isEmpty()) return
        val old = _state.value
        save(old + (uri to change(old[uri] ?: SongRecord())))
    }

    private fun save(next: Map<String, SongRecord>) {
        _state.value = next
        io.execute {
            if (next !== _state.value) return@execute  // (a newer one follows)
            try {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.bufferedWriter().use { w ->
                    w.write(HEADER + "\n")
                    for ((u, r) in next) w.write("${escape(u)}\t${r.added}\t${r.favorite}\t${r.plays}\t${r.lastPlayed}\n")
                }
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }  // (Windows won't rename over a file)
            } catch (e: Exception) {
                System.err.println("Couldn't save the song history: $e")
            }
        }
    }

    /** Waits until what's been changed is written (the app is closing; tests). */
    fun flush() { runCatching { io.submit {}.get() } }

    private fun load(): Map<String, SongRecord> = try {
        // (closed between deleting and renaming: the temporary file is complete)
        val from = file.takeIf { it.isFile } ?: File(file.parentFile, file.name + ".tmp")
        if (!from.isFile) emptyMap() else from.useLines { lines ->
            val it = lines.iterator()
            if (!it.hasNext() || it.next() != HEADER) return@useLines emptyMap()
            val map = LinkedHashMap<String, SongRecord>()
            for (line in it) {
                val f = line.split('\t')
                if (f.size != 5 || f[0].isEmpty()) continue
                map[unescape(f[0])] = SongRecord(f[1].toLongOrNull() ?: 0, f[2].toLongOrNull() ?: 0, f[3].toIntOrNull() ?: 0, f[4].toLongOrNull() ?: 0)
            }
            map
        }
    } catch (e: Exception) {
        System.err.println("Couldn't read the song history: $e")
        emptyMap()
    }

    companion object {
        const val HEADER = "allmeyn-history\t1"
        /** Both kept: the earlier date added, a favorite in either, the higher count (importing twice adds nothing). */
        fun merge(a: SongRecord, b: SongRecord) = SongRecord(
            added = if (a.added > 0 && b.added > 0) minOf(a.added, b.added) else maxOf(a.added, b.added),
            favorite = if (a.favorite > 0) a.favorite else b.favorite,
            plays = maxOf(a.plays, b.plays), lastPlayed = maxOf(a.lastPlayed, b.lastPlayed),
        )

        /** The longest a list gets (favorites: all of them). */
        const val LIMIT = 100

        // (a tab or line break in a path: marked by a leading "%", which no path or URI starts with)
        internal fun escape(s: String) = if (s.none { it == '\t' || it == '\n' || it == '\r' }) s else
            s.replace("%", "%25").replace("\t", "%09").replace("\n", "%0A").replace("\r", "%0D").let { "%$it" }
        internal fun unescape(s: String) = if (!s.startsWith("%")) s else
            s.drop(1).replace("%0D", "\r").replace("%0A", "\n").replace("%09", "\t").replace("%25", "%")

        /** The songs of [list], in its order; only those in the library ([byUri]). */
        fun songs(list: SmartList, records: Map<String, SongRecord>, byUri: Map<String, Track>): List<Track> {
            fun pick(order: Comparator<Pair<Track, SongRecord>>, limit: Int, keep: (SongRecord) -> Boolean) =
                records.mapNotNull { (u, r) -> if (keep(r)) byUri[u]?.let { it to r } else null }.sortedWith(order).take(limit).map { it.first }
            return when (list) {
                SmartList.FAVORITES -> pick(compareByDescending { it.second.favorite }, Int.MAX_VALUE) { it.favorite > 0 }
                // (songs added together stay in album order)
                SmartList.RECENTLY_ADDED -> records
                    .mapNotNull { (u, r) -> if (r.added > 0) byUri[u]?.let { Triple(it, r.added / ADDED_TOGETHER_MS, LibraryIndex.albumKey(it)) } else null }
                    .sortedWith(
                        compareByDescending<Triple<Track, Long, String>> { it.second }.thenBy { it.third }
                            .then { a, b -> LibraryIndex.trackOrder.compare(a.first, b.first) },
                    ).take(LIMIT).map { it.first }
                SmartList.RECENTLY_PLAYED -> pick(compareByDescending { it.second.lastPlayed }, LIMIT) { it.lastPlayed > 0 }
                SmartList.MOST_PLAYED -> pick(compareByDescending<Pair<Track, SongRecord>> { it.second.plays }.thenByDescending { it.second.lastPlayed }, LIMIT) { it.plays > 0 }
            }
        }

        private const val ADDED_TOGETHER_MS = 24 * 3_600_000L
    }
}

/**
 * Decides when a song counts as played: 30 s of it heard, or half of a shorter one; once each time
 * it starts. Fed with the time played ([heard]); paused time and skips through a song don't count.
 */
class PlayCounter {
    private var uri = ""
    private var ms = 0L
    private var counted = false

    /** A song starts (also the same one again, on repeat). */
    fun start(uri: String) { this.uri = uri; ms = 0; counted = false }

    /** [playedMs] more of [uri] were played; true when this makes it count. */
    fun heard(uri: String, durationMs: Long, playedMs: Long): Boolean {
        if (uri != this.uri) start(uri)
        if (uri.isEmpty() || counted) return false
        ms += playedMs.coerceIn(0, 5_000)  // (a longer gap: the device slept)
        val enough = if (durationMs in 1 until 60_000) durationMs / 2 else 30_000
        counted = ms >= enough
        return counted
    }
}
