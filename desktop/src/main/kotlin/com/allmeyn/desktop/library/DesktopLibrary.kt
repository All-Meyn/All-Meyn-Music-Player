package com.allmeyn.desktop.library

import com.allmeyn.player.dsp.MeasuredGain
import com.allmeyn.player.dsp.SongSettings
import com.allmeyn.desktop.engine.SongScan
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.allmeyn.desktop.engine.NativeEngine
import com.allmeyn.player.library.Album
import com.allmeyn.player.library.Artist
import com.allmeyn.player.library.FolderNode
import com.allmeyn.player.library.LibraryIndex
import com.allmeyn.player.library.LibrarySort
import com.allmeyn.player.library.SongHistory
import com.allmeyn.player.library.Track
import java.io.File
import java.util.prefs.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The library grouped for the screens; built once per scan (the Android app's LibraryIndex). */
class LibraryView(val tracks: List<Track>) {
    val albums: List<Album> = LibraryIndex.albums(tracks)
    val artists: List<Artist> = LibraryIndex.artists(albums)
    val genres: List<Artist> = LibraryIndex.genres(albums)
    val composers: List<Artist> = LibraryIndex.composers(albums)
    val songs: List<Track> = LibraryIndex.tracksByTitle(tracks)
    val folders: List<FolderNode> = LibraryIndex.folderTree(tracks)
    val search = LibraryIndex.SearchIndex(artists, albums, tracks)
    val byUri: Map<String, Track> = tracks.associateBy { it.uri }
    val isEmpty get() = tracks.isEmpty()
}

/** Music folders, the scanned library and its cache. Use from the UI thread. */
class DesktopLibrary(private val dataDir: File = defaultDataDir()) {
    private val prefs = Preferences.userRoot().node("com/allmeyn/desktop")
    private val cacheFile = File(dataDir, "library.tsv")
    private val covers = CoverStore(File(dataDir, "covers"))
    val playlists = DesktopPlaylists(dataDir)
    /** Favorites and play history. */
    val history = SongHistory(File(dataDir, "song_history.tsv"))
    /** The queue saved between runs (QueueStore). */
    val queueFile = File(dataDir, "queue.tsv")

    /** The order of the Albums and Songs lists. */
    var albumSort by mutableStateOf(LibrarySort.of(prefs.get("albumSort", null), LibrarySort.ARTIST))
        private set
    var songSort by mutableStateOf(LibrarySort.of(prefs.get("songSort", null), LibrarySort.TITLE))
        private set
    fun sortAlbumsBy(s: LibrarySort) { albumSort = s; prefs.put("albumSort", s.id) }
    fun sortSongsBy(s: LibrarySort) { songSort = s; prefs.put("songSort", s.id) }

    var folders by mutableStateOf(prefs.get(KEY_FOLDERS, "").split('\n').filter { it.isNotBlank() })
        private set
    var view by mutableStateOf(LibraryView(emptyList()))
        private set
    var loaded by mutableStateOf(false)
        private set
    /** "done / total" while scanning, null otherwise. */
    var scanProgress by mutableStateOf<Pair<Int, Int>?>(null)
        private set

    /** Shows the cached library at once, then rescans for changes. */
    suspend fun start() {
        view = measured(LibraryView(withContext(Dispatchers.IO) { LibraryCache.read(cacheFile) }))
        loaded = true
        rescan()
    }

    /** Album gain for files without ReplayGain tags needs each song's album (analyses are by path, per CUE track). */
    private fun measured(v: LibraryView): LibraryView {
        history.librarySeen(v.tracks)
        SongSettings.albums = HashMap<String, String>().apply { for (a in v.albums) for (t in a.tracks) put(t.uri, a.key) }
        MeasuredGain.setLibrary(v.albums.map { a -> a.tracks.map { it.uri } })
        return v
    }

    suspend fun rescan() {
        if (scanProgress != null || !NativeEngine.isReady) return
        scanProgress = 0 to 0
        try {
            val scanner = LibraryScanner(
                readTags = { f -> FileTags.from(NativeEngine.readTags(f.absolutePath)) },
                readCover = { f -> NativeEngine.readCover(f.absolutePath) },
                covers = covers,
            )
            val roots = folders.map(::File)
            val previous = view.tracks
            val tracks = withContext(Dispatchers.IO) {
                scanner.scan(roots, previous) { done, total -> if (done % 25 == 0 || done == total) scanProgress = done to total }
                    .also { LibraryCache.write(cacheFile, it) }
            }
            view = measured(LibraryView(tracks))
            SongScan.analyseLibrary(tracks.map { it.uri })  // auto settings per song: in the background
        } finally {
            scanProgress = null
        }
    }

    suspend fun addFolder(path: String) {
        if (path in folders) return
        saveFolders(folders + path)
        rescan()
    }

    suspend fun removeFolder(path: String) {
        saveFolders(folders - path)
        rescan()
    }

    private fun saveFolders(list: List<String>) {
        folders = list
        prefs.put(KEY_FOLDERS, list.joinToString("\n"))
    }

    companion object {
        private const val KEY_FOLDERS = "musicFolders"

        /** %LOCALAPPDATA%\All-Meyn (library cache, covers). */
        fun defaultDataDir(): File =
            File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + File.separator + ".allmeyn"), "All-Meyn")
    }
}
