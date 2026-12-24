package com.allmeyn.player.library

/** One audio file in the library. Strings are never null so the JSON cache stays simple. */
data class Track(
    val uri: String,
    val root: String,          // tree URI of the music folder it was found under
    val folder: String,        // path of its folder from the music folder, e.g. "Music/Yes - Big Generator"
    val fileName: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val trackNo: Int,
    val discNo: Int,
    val year: Int,
    val durationMs: Long,
    val format: String,        // e.g. "FLAC", "DSF DSD64", "APE"
    val sampleRate: Int,       // Hz (DSD: the DSD rate)
    val bits: Int,             // 0 if unknown; 1 for DSD
    val art: String,           // path of the cached cover image, "" if none
    val modified: Long,
    val size: Long,
    /** Classical: the composition (WORK), its movement's name and number; "" / 0 if untagged. */
    val work: String = "",
    val movement: String = "",
    val movementNo: Int = 0,
    /** Mastered with 50/15 µs pre-emphasis (CUE FLAGS PRE or a PRE_EMPHASIS tag): played de-emphasised. */
    val preEmphasis: Boolean = false,
    /** As tagged; several in one tag are split by [LibraryIndex.genres] / [LibraryIndex.composers]. */
    val genre: String = "",
    val composer: String = "",
) {
    /** A CUE sheet's track: a stretch of one file (see [CueRef]); null for a file of its own. */
    val cue: CueRef? get() = CueRef.parse(uri)

    /** The file this track plays from (a CUE track's image, otherwise the track itself). */
    val fileUri: String get() = cue?.fileUri ?: uri

    /** Album artist if tagged, otherwise the track artist. */
    val albumArtistOrArtist get() = albumArtist.ifBlank { artist }

    /** e.g. "FLAC · 24/96" or "DSF DSD64". */
    val qualityLabel: String
        get() = when {
            format.contains("DSD") -> format
            sampleRate > 0 && bits > 0 -> "$format · $bits/${khz(sampleRate)}"
            sampleRate > 0 -> "$format · ${khz(sampleRate)} kHz"
            else -> format
        }

    private fun khz(hz: Int) = if (hz % 1000 == 0) "${hz / 1000}" else "%.1f".format(hz / 1000.0)
}

/**
 * A track of a CUE sheet: [startMs] to [endMs] (0 = the end) of [fileUri]. Its uri is the file's
 * plus `|cue|<number>|<startMs>|<endMs>` ('|' never appears in a content URI, where it would be
 * %7C, nor in a Windows path). Shared by both apps.
 */
data class CueRef(val fileUri: String, val number: Int, val startMs: Long, val endMs: Long) {
    val uri: String get() = "$fileUri$MARK$number|$startMs|$endMs"

    companion object {
        const val MARK = "|cue|"

        fun parse(uri: String): CueRef? {
            val i = uri.indexOf(MARK)
            if (i < 0) return null
            val f = uri.substring(i + MARK.length).split('|')
            if (f.size != 3) return null
            return CueRef(uri.substring(0, i), f[0].toIntOrNull() ?: return null, f[1].toLongOrNull() ?: return null, f[2].toLongOrNull() ?: return null)
        }
    }
}

data class Album(
    val key: String,
    val title: String,
    val artist: String,
    val year: Int,
    val tracks: List<Track>,
    val art: String,
) {
    val durationMs get() = tracks.sumOf { it.durationMs }
}

data class Artist(val name: String, val albums: List<Album>) {
    val trackCount get() = albums.sumOf { it.tracks.size }
}

/** How a list of albums or songs is ordered. [id] is saved: don't rename. */
enum class LibrarySort(val id: String, val label: String) {
    TITLE("title", "Title"), ARTIST("artist", "Artist"), YEAR("year", "Year, newest first"), ADDED("added", "Recently added");

    companion object {
        fun of(id: String?, default: LibrarySort) = entries.firstOrNull { it.id == id } ?: default
    }
}

/** A folder in the Folders tab: sub-folders by name and the tracks directly inside it. */
data class FolderNode(
    val path: String,
    val name: String,
    val children: List<FolderNode>,
    val tracks: List<Track>,
)

/** Grouping and sorting of the library. Pure functions, unit-tested. */
object LibraryIndex {
    private val collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
    private val byName = Comparator<String> { a, b -> collator.compare(sortKey(a), sortKey(b)) }

    /** "The Beatles" sorts under B. */
    fun sortKey(s: String) = s.trim().removePrefix("The ").removePrefix("the ")

    fun albumKey(t: Track): String {
        val album = t.album.ifBlank { "\u0000" + t.root + "/" + t.folder }
        return t.albumArtistOrArtist.lowercase() + "\u0001" + album.lowercase()
    }

    fun albums(tracks: List<Track>): List<Album> =
        tracks.groupBy(::albumKey).map { (key, list) ->
            val sorted = list.sortedWith(trackOrder)
            val first = sorted.first()
            Album(
                key = key,
                title = first.album.ifBlank { first.folder.substringAfterLast('/').ifBlank { "Unknown album" } },
                artist = first.albumArtistOrArtist.ifBlank { "Unknown artist" },
                year = sorted.maxOf { it.year },
                tracks = sorted,
                art = sorted.firstOrNull { it.art.isNotEmpty() }?.art ?: "",
            )
        }.sortedWith(compareBy(byName) { a: Album -> a.artist }.thenBy { it.year }.thenBy(byName) { it.title })

    fun artists(albums: List<Album>): List<Artist> =
        albums.groupBy { it.artist.lowercase() }
            .map { (_, list) -> Artist(list.first().artist, list.sortedWith(compareBy<Album> { it.year }.thenBy(byName) { it.title })) }
            .sortedWith(compareBy(byName) { it.name })

    /** [albums] (in the library's order: by artist) as [sort] has them; [added] = when a song came into the library. */
    fun sortAlbums(albums: List<Album>, sort: LibrarySort, added: (String) -> Long): List<Album> = when (sort) {
        LibrarySort.ARTIST -> albums
        LibrarySort.TITLE -> albums.sortedWith(compareBy(byName) { it.title })
        LibrarySort.YEAR -> albums.sortedByDescending { it.year }  // (unknown = 0: last)
        LibrarySort.ADDED -> albums.map { a -> a to a.tracks.maxOf { added(it.uri) } / DAY_MS }.sortedByDescending { it.second }.map { it.first }
    }

    /** Songs in [sort]'s order; within an artist, year or day in album order. */
    fun sortTracks(tracks: List<Track>, sort: LibrarySort, added: (String) -> Long): List<Track> {
        if (sort == LibrarySort.TITLE) return tracksByTitle(tracks)
        val inAlbums = albums(tracks).flatMap { it.tracks }
        return when (sort) {
            LibrarySort.ARTIST -> inAlbums.sortedWith(compareBy(byName) { it.artist.ifBlank { it.albumArtistOrArtist } })
            LibrarySort.YEAR -> inAlbums.sortedByDescending { it.year }
            else -> inAlbums.map { it to added(it.uri) / DAY_MS }.sortedByDescending { it.second }.map { it.first }
        }
    }

    private const val DAY_MS = 24 * 3_600_000L

    /**
     * The library by genre or composer ([namesOf] a song): each name with its albums, holding only
     * the songs that have it. As [Artist]s, so they're shown and played the same way.
     */
    fun groups(albums: List<Album>, namesOf: (Track) -> List<String>): List<Artist> {
        val names = HashMap<String, String>()  // folded -> as first tagged
        val found = LinkedHashMap<String, LinkedHashMap<Album, MutableList<Track>>>()
        for (a in albums) for (t in a.tracks) for (n in namesOf(t)) {
            val key = fold(n)
            names.putIfAbsent(key, n)
            found.getOrPut(key) { LinkedHashMap() }.getOrPut(a) { mutableListOf() } += t
        }
        return found.map { (key, of) -> Artist(names.getValue(key), of.map { (a, own) -> if (own.size == a.tracks.size) a else a.copy(tracks = own) }) }
            .sortedWith(compareBy(byName) { it.name })
    }

    fun genres(albums: List<Album>): List<Artist> = groups(albums) { genres(it.genre) }
    fun composers(albums: List<Album>): List<Artist> = groups(albums) { composers(it.composer) }

    /**
     * "Rock; Pop", "Rock, Pop" and "Rock / Pop" are two genres, "Singer/Songwriter" is one. ID3's
     * numbers ("(17)", "17") are named, "(4)Eurodisco" is Eurodisco.
     */
    fun genres(tag: String): List<String> = names(tag, Regex("[;,\u0000]| / ")).map { g ->
        val m = Regex("^\\((\\d+)\\)(.*)$").find(g)
        val number = (m?.groupValues?.get(1) ?: g).toIntOrNull()
        m?.groupValues?.get(2)?.trim()?.ifEmpty { null } ?: number?.let { ID3_GENRES.getOrNull(it) } ?: g
    }.distinctBy(::fold)

    /** Several composers are split at ";" and " / " (a comma can be "Bach, Johann Sebastian"). */
    fun composers(tag: String): List<String> = names(tag, Regex("[;\u0000]| / "))

    private fun names(tag: String, split: Regex): List<String> =
        if (tag.isBlank()) emptyList() else tag.split(split).map { it.trim() }.filter { it.isNotEmpty() }.distinctBy(::fold)

    /** ID3v1's genres, by number. */
    private val ID3_GENRES = (
        "Blues|Classic Rock|Country|Dance|Disco|Funk|Grunge|Hip-Hop|Jazz|Metal|New Age|Oldies|Other|Pop|R&B|Rap|Reggae|Rock|Techno|" +
            "Industrial|Alternative|Ska|Death Metal|Pranks|Soundtrack|Euro-Techno|Ambient|Trip-Hop|Vocal|Jazz+Funk|Fusion|Trance|Classical|" +
            "Instrumental|Acid|House|Game|Sound Clip|Gospel|Noise|Alternative Rock|Bass|Soul|Punk|Space|Meditative|Instrumental Pop|" +
            "Instrumental Rock|Ethnic|Gothic|Darkwave|Techno-Industrial|Electronic|Pop-Folk|Eurodance|Dream|Southern Rock|Comedy|Cult|" +
            "Gangsta|Top 40|Christian Rap|Pop/Funk|Jungle|Native American|Cabaret|New Wave|Psychedelic|Rave|Showtunes|Trailer|Lo-Fi|" +
            "Tribal|Acid Punk|Acid Jazz|Polka|Retro|Musical|Rock & Roll|Hard Rock"
        ).split('|')

    /**
     * Classical albums: the work [t] starts, if it's the first track of a new one in [album]'s order
     * (shown as a heading above its movements); null otherwise.
     */
    fun workHeading(album: List<Track>, index: Int): String? {
        val w = album[index].work.trim()
        if (w.isEmpty()) return null
        return if (index == 0 || album[index - 1].work.trim() != w) w else null
    }

    /** Classical and pre-emphasis tags, from free-form tags by lower-case name (both apps' tag readers). */
    data class Extras(val work: String, val movement: String, val movementNo: Int, val preEmphasis: Boolean)

    fun extras(tags: Map<String, String>): Extras {
        val mv = tags["movement"]?.trim().orEmpty()
        val mvNo = parseNumber(tags["movementnumber"] ?: mv.takeIf { it.firstOrNull()?.isDigit() == true })
        val name = (tags["movementname"] ?: tags["movement name"])?.trim() ?: mv.takeIf { mvNo == 0 }.orEmpty()
        val pre = (tags["pre_emphasis"] ?: tags["preemphasis"] ?: tags["emphasis"])?.trim()?.lowercase()
        return Extras(
            work = (tags["work"] ?: tags["\u00a9wrk"]).orEmpty().trim(),
            movement = name,
            movementNo = mvNo,
            preEmphasis = pre != null && pre in setOf("1", "yes", "true", "on", "50/15", "50/15us", "50/15 µs"),
        )
    }

    fun tracksByTitle(tracks: List<Track>): List<Track> = tracks.sortedWith(compareBy(byName) { it.title })

    val trackOrder: Comparator<Track> =
        compareBy<Track> { it.discNo }.thenBy { if (it.trackNo > 0) it.trackNo else Int.MAX_VALUE }.thenBy(byName) { it.fileName }

    fun folderTree(tracks: List<Track>): List<FolderNode> {
        // Note: named "own", not "tracks": inside this local class a bare "tracks" would resolve to
        // the function parameter (locals win over members) and every folder would get every track.
        class Mutable(val path: String, val name: String) {
            val children = sortedMapOf<String, Mutable>(byName)
            val own = mutableListOf<Track>()
            fun freeze(): FolderNode = FolderNode(path, name, children.values.map { it.freeze() }, own.sortedWith(trackOrder))
        }
        val top = sortedMapOf<String, Mutable>(byName)
        for (t in tracks) {
            val parts = t.folder.split('/').filter { it.isNotEmpty() }.ifEmpty { listOf("Music") }
            var level = top
            var node: Mutable? = null
            var path = ""
            for (p in parts) {
                path = if (path.isEmpty()) p else "$path/$p"
                val n = level.getOrPut(p) { Mutable(path, p) }
                node = n
                level = n.children
            }
            node!!.own += t
        }
        return top.values.map { it.freeze() }
    }

    /** What a search found, each list in the library's usual order. */
    data class SearchResults(val artists: List<Artist>, val albums: List<Album>, val tracks: List<Track>) {
        val isEmpty get() = artists.isEmpty() && albums.isEmpty() && tracks.isEmpty()
    }

    /** Lower case, accents removed: "Beyoncé" matches "beyonce". */
    fun fold(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()

    /**
     * Every word of [query] must appear somewhere in the item's text, in any order:
     * "yes love" finds "Rhythm Of Love" by Yes. Blank query finds nothing.
     */
    fun search(query: String, artists: List<Artist>, albums: List<Album>, tracks: List<Track>): SearchResults =
        SearchIndex(artists, albums, tracks).find(query)

    /** Search text prepared once per library, so typing only does substring checks. */
    class SearchIndex(artists: List<Artist>, albums: List<Album>, tracks: List<Track>) {
        private val artists = artists.map { it to fold(it.name) }
        private val albums = albums.map { it to fold("${it.title} ${it.artist} ${it.year.takeIf { y -> y > 0 } ?: ""}") }
        private val tracks = tracksByTitle(tracks).map { it to fold("${it.title} ${it.artist} ${it.album} ${it.albumArtist} ${it.composer}") }

        fun find(query: String): SearchResults {
            val words = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) return SearchResults(emptyList(), emptyList(), emptyList())
            fun <T> List<Pair<T, String>>.hits() = filter { (_, text) -> words.all { text.contains(it) } }.map { it.first }
            return SearchResults(artists.hits(), albums.hits(), tracks.hits())
        }
    }

    /** "3", "03", "3/12" -> 3; anything else -> 0. */
    fun parseNumber(s: String?): Int = s?.trim()?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0

    /** "1987", "1987-06-15" -> 1987. */
    fun parseYear(s: String?): Int = s?.trim()?.take(4)?.toIntOrNull() ?: 0
}
