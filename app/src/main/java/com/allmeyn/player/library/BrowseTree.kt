package com.allmeyn.player.library

import java.util.Base64

/**
 * The library as other apps browse it (Android Auto, a car's screen, Wear, assistants):
 * Albums / Artists / Playlists / Songs, and what to play when an item is picked. Pure Kotlin,
 * unit-tested; PlaybackService turns [Item]s into MediaItems.
 *
 * Ids: "album:<key>", "artist:<name>", "playlist:<id>" (keys base64url, since album keys hold
 * control characters); a song is "<list id>|s|<uri>" so picking it plays its whole list from there.
 */
object BrowseTree {
    const val ROOT = "root"
    const val ALBUMS = "albums"
    const val ARTISTS = "artists"
    const val PLAYLISTS = "playlists"
    const val SONGS = "songs"
    private const val SONG = "|s|"

    class Library(
        val tracks: List<Track>,
        val albums: List<Album>,
        val artists: List<Artist>,
        val playlists: List<Playlist>,
    ) {
        val byUri: Map<String, Track> by lazy { tracks.associateBy { it.uri } }
        val songs: List<Track> by lazy { LibraryIndex.tracksByTitle(tracks) }
        val search: LibraryIndex.SearchIndex by lazy { LibraryIndex.SearchIndex(artists, albums, tracks) }
    }

    /** One entry: a folder to open ([playable] too for albums and playlists) or a song ([track]). */
    data class Item(
        val id: String,
        val title: String,
        val subtitle: String,
        val art: String,
        val browsable: Boolean,
        val playable: Boolean,
        val track: Track? = null,
        /** Show this folder's children as a grid of covers (albums). */
        val gridChildren: Boolean = false,
    )

    /** A song (not a list): adding it to the queue adds just that song. */
    fun isSong(id: String) = id.contains(SONG)

    fun root() = Item(ROOT, "All-Meyn", "", "", browsable = true, playable = false)

    /** [parentId]'s children, or null if there's no such folder. */
    fun children(lib: Library, parentId: String): List<Item>? = when {
        parentId == ROOT -> listOf(
            Item(ALBUMS, "Albums", "${lib.albums.size}", "", browsable = true, playable = false, gridChildren = true),
            Item(ARTISTS, "Artists", "${lib.artists.size}", "", browsable = true, playable = false),
            Item(PLAYLISTS, "Playlists", "${lib.playlists.size}", "", browsable = true, playable = false),
            Item(SONGS, "Songs", "${lib.tracks.size}", "", browsable = true, playable = false),
        )
        parentId == ALBUMS -> lib.albums.map(::albumItem)
        parentId == ARTISTS -> lib.artists.map { a ->
            Item(artistId(a.name), a.name, albumsLabel(a.albums.size), a.albums.firstOrNull { it.art.isNotEmpty() }?.art.orEmpty(),
                browsable = true, playable = false, gridChildren = true)
        }
        parentId == PLAYLISTS -> lib.playlists.map { p ->
            Item(playlistId(p.id), p.name, songsLabel(p.uris.size), playlistTracks(lib, p).firstOrNull { it.art.isNotEmpty() }?.art.orEmpty(),
                browsable = true, playable = true)
        }
        else -> list(lib, parentId)?.let { (tracks, _) -> tracks.map { songItem(parentId, it) } }
            ?: artist(lib, parentId)?.albums?.map(::albumItem)
    }

    /** The item [id] itself (for a controller that asks), or null. */
    fun item(lib: Library, id: String): Item? {
        if (id == ROOT) return root()
        children(lib, ROOT)!!.firstOrNull { it.id == id }?.let { return it }
        val song = id.indexOf(SONG)
        if (song >= 0) {
            val track = lib.byUri[decode(id.substring(song + SONG.length)) ?: return null] ?: return null
            return songItem(id.substring(0, song), track)
        }
        album(lib, id)?.let { return albumItem(it) }
        artist(lib, id)?.let { a -> return children(lib, ARTISTS)!!.firstOrNull { it.id == artistId(a.name) } }
        return children(lib, PLAYLISTS)!!.firstOrNull { it.id == id }
    }

    /**
     * What to play for [id]: a song plays its list (album, playlist, all songs) from that song;
     * an album or playlist from the start. Null if [id] isn't playable.
     */
    fun queueFor(lib: Library, id: String): Pair<List<Track>, Int>? {
        val song = id.indexOf(SONG)
        if (song < 0) return list(lib, id)?.takeIf { it.first.isNotEmpty() }
        val uri = decode(id.substring(song + SONG.length)) ?: return null
        val parent = id.substring(0, song)
        val tracks = list(lib, parent)?.first
        val at = tracks?.indexOfFirst { it.uri == uri } ?: -1
        if (tracks != null && at >= 0) return tracks to at
        return lib.byUri[uri]?.let { listOf(it) to 0 }  // its list changed meanwhile: just the song
    }

    /**
     * "Play <query>" from a voice assistant: the best album, else the artist's songs, else the
     * matching songs. A blank query ("play music") plays the whole library by album.
     */
    fun playFromSearch(lib: Library, query: String): List<Track> {
        if (query.isBlank()) return lib.albums.flatMap { it.tracks }
        val r = lib.search.find(query)
        val q = LibraryIndex.fold(query.trim())
        // An exact title or artist wins over a partial one.
        r.albums.firstOrNull { LibraryIndex.fold(it.title) == q }?.let { return it.tracks }
        r.artists.firstOrNull { LibraryIndex.fold(it.name) == q }?.let { a -> return a.albums.flatMap { it.tracks } }
        r.tracks.firstOrNull { LibraryIndex.fold(it.title) == q }?.let { return listOf(it) + (r.tracks - it) }
        r.albums.firstOrNull()?.let { return it.tracks }
        r.artists.firstOrNull()?.let { a -> return a.albums.flatMap { it.tracks } }
        return r.tracks
    }

    /** Search results for a car's search box: albums, then songs. */
    fun search(lib: Library, query: String): List<Item> {
        val r = lib.search.find(query)
        return r.albums.map(::albumItem) + r.tracks.map { songItem(SONGS, it) }
    }

    // ---- ids -----------------------------------------------------------------------------------

    private fun albumId(key: String) = "album:" + encode(key)
    private fun artistId(name: String) = "artist:" + encode(name.lowercase())
    private fun playlistId(id: String) = "playlist:" + encode(id)

    private fun encode(s: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
    private fun decode(s: String): String? = runCatching { String(Base64.getUrlDecoder().decode(s)) }.getOrNull()

    private fun album(lib: Library, id: String): Album? =
        if (!id.startsWith("album:")) null else decode(id.removePrefix("album:"))?.let { k -> lib.albums.firstOrNull { it.key == k } }

    private fun artist(lib: Library, id: String): Artist? =
        if (!id.startsWith("artist:")) null else decode(id.removePrefix("artist:"))?.let { n -> lib.artists.firstOrNull { it.name.lowercase() == n } }

    private fun playlist(lib: Library, id: String): Playlist? =
        if (!id.startsWith("playlist:")) null else decode(id.removePrefix("playlist:"))?.let { i -> lib.playlists.firstOrNull { it.id == i } }

    private fun playlistTracks(lib: Library, p: Playlist) = p.uris.mapNotNull { lib.byUri[it] }

    /** The songs of a list [id] (album, playlist, all songs), with 0 as the start. */
    private fun list(lib: Library, id: String): Pair<List<Track>, Int>? = when {
        id == SONGS -> lib.songs to 0
        id.startsWith("album:") -> album(lib, id)?.let { it.tracks to 0 }
        id.startsWith("playlist:") -> playlist(lib, id)?.let { playlistTracks(lib, it) to 0 }
        else -> null
    }

    private fun albumItem(a: Album) =
        Item(albumId(a.key), a.title, listOfNotNull(a.artist, a.year.takeIf { it > 0 }?.toString()).joinToString(" · "), a.art,
            browsable = true, playable = true)

    private fun songItem(parentId: String, t: Track) =
        Item(parentId + SONG + encode(t.uri), t.title, t.artist.ifBlank { t.albumArtistOrArtist }, t.art,
            browsable = false, playable = true, track = t)

    private fun albumsLabel(n: Int) = if (n == 1) "1 album" else "$n albums"
    private fun songsLabel(n: Int) = if (n == 1) "1 song" else "$n songs"
}
