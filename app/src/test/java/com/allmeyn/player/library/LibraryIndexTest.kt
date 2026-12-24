package com.allmeyn.player.library

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryIndexTest {
    private fun t(
        title: String, artist: String = "Yes", album: String = "Big Generator", albumArtist: String = "",
        track: Int = 0, disc: Int = 0, folder: String = "Music/Yes", file: String = "$title.flac", year: Int = 1987,
    ) = Track(
        uri = "content://x/$folder/$file", root = "content://root", folder = folder, fileName = file, title = title,
        artist = artist, album = album, albumArtist = albumArtist, trackNo = track, discNo = disc, year = year,
        durationMs = 1000, format = "FLAC", sampleRate = 44100, bits = 16, art = "", modified = 0, size = 0,
    )

    @Test fun groupsAlbumsAndOrdersTracks() {
        val tracks = listOf(
            t("Shoot High", track = 3), t("Rhythm of Love", track = 1), t("Big Generator", track = 2),
            t("Owner", artist = "Yes", album = "90125", track = 1, year = 1983),
        )
        val albums = LibraryIndex.albums(tracks)
        assertEquals(listOf("90125", "Big Generator"), albums.map { it.title }) // same artist: by year
        assertEquals(listOf("Rhythm of Love", "Big Generator", "Shoot High"), albums[1].tracks.map { it.title })
    }

    @Test fun compilationsGroupByAlbumArtist() {
        val tracks = listOf(
            t("A", artist = "One", album = "Hits", albumArtist = "Various", track = 1),
            t("B", artist = "Two", album = "Hits", albumArtist = "Various", track = 2),
        )
        val albums = LibraryIndex.albums(tracks)
        assertEquals(1, albums.size)
        assertEquals("Various", albums[0].artist)
    }

    @Test fun untaggedFilesGroupByFolder() {
        val tracks = listOf(
            t("x", artist = "", album = "", folder = "Music/Rips/Disc A"),
            t("y", artist = "", album = "", folder = "Music/Rips/Disc A"),
            t("z", artist = "", album = "", folder = "Music/Rips/Disc B"),
        )
        val albums = LibraryIndex.albums(tracks)
        assertEquals(listOf("Disc A", "Disc B"), albums.map { it.title })
        assertEquals("Unknown artist", albums[0].artist)
    }

    @Test fun multiDiscOrder() {
        val tracks = listOf(t("d2t1", disc = 2, track = 1), t("d1t2", disc = 1, track = 2), t("d1t1", disc = 1, track = 1))
        assertEquals(listOf("d1t1", "d1t2", "d2t1"), LibraryIndex.albums(tracks)[0].tracks.map { it.title })
    }

    @Test fun artistsIgnoreLeadingThe() {
        val tracks = listOf(t("a", artist = "The Beatles", album = "Help"), t("b", artist = "Abba", album = "Gold"), t("c", artist = "Cream", album = "Wheels"))
        assertEquals(listOf("Abba", "The Beatles", "Cream"), LibraryIndex.artists(LibraryIndex.albums(tracks)).map { it.name })
    }

    @Test fun folderTree() {
        val tracks = listOf(t("a", folder = "Music/Yes/Big Generator"), t("b", folder = "Music/Yes/90125"), t("c", folder = "Music"))
        val tree = LibraryIndex.folderTree(tracks)
        assertEquals(1, tree.size)
        val music = tree[0]
        assertEquals(listOf("c"), music.tracks.map { it.title })
        assertEquals(listOf("90125", "Big Generator"), music.children.single().children.map { it.name })
        assertEquals("Music/Yes/Big Generator", music.children.single().children[1].path)
    }

    @Test fun numbersAndYears() {
        assertEquals(3, LibraryIndex.parseNumber("3/12"))
        assertEquals(7, LibraryIndex.parseNumber(" 07 "))
        assertEquals(0, LibraryIndex.parseNumber("A1"))
        assertEquals(1987, LibraryIndex.parseYear("1987-06-15"))
        assertEquals(0, LibraryIndex.parseYear(""))
    }

    @Test fun qualityLabels() {
        assertEquals("FLAC · 16/44.1", t("a").qualityLabel)
        assertEquals("FLAC · 24/96", t("a").copy(bits = 24, sampleRate = 96000).qualityLabel)
        assertEquals("DSF DSD64", t("a").copy(format = "DSF DSD64", sampleRate = 2822400, bits = 1).qualityLabel)
    }

    @Test fun searchMatchesAllWordsAnyField() {
        val tracks = listOf(
            t("Rhythm Of Love", track = 1), t("Shoot High Aim Low", track = 3),
            t("Owner Of A Lonely Heart", album = "90125", year = 1983),
            t("Seeds", artist = "Jan Hammer", album = "Beyond the Mind's Eye", year = 1992),
        )
        val albums = LibraryIndex.albums(tracks)
        val artists = LibraryIndex.artists(albums)
        fun s(q: String) = LibraryIndex.search(q, artists, albums, tracks)

        assertEquals(listOf("Rhythm Of Love"), s("yes love").tracks.map { it.title })
        assertEquals(listOf("Jan Hammer"), s("HAMMER").artists.map { it.name })
        assertEquals(listOf("90125"), s("1983").albums.map { it.title })
        assertEquals(listOf("Beyond the Mind's Eye"), s("mind").albums.map { it.title })
        assertEquals(4, s("e").tracks.size) // every track mentions an "e" somewhere
        assertEquals(true, s("   ").isEmpty)
        assertEquals(true, s("zeppelin").isEmpty)
    }

    @Test fun searchIgnoresAccents() {
        val tracks = listOf(t("Déjà Vu", artist = "Beyoncé", album = "B'Day"))
        val albums = LibraryIndex.albums(tracks)
        val r = LibraryIndex.search("beyonce deja", LibraryIndex.artists(albums), albums, tracks)
        assertEquals(listOf("Déjà Vu"), r.tracks.map { it.title })
        assertEquals(0, r.artists.size) // "deja" isn't in the artist name
        val a = LibraryIndex.search("BEYONCE", LibraryIndex.artists(albums), albums, tracks)
        assertEquals(listOf("Beyoncé"), a.artists.map { it.name })
    }

    @Test fun splitsGenresAndComposers() {
        assertEquals(listOf("Rock", "Pop"), LibraryIndex.genres("Rock; Pop;rock"))
        assertEquals(listOf("Classical", "Baroque"), LibraryIndex.genres("Classical, Baroque"))
        assertEquals(listOf("Singer/Songwriter"), LibraryIndex.genres("Singer/Songwriter"))
        assertEquals(listOf("Rock"), LibraryIndex.genres("(17)"))
        assertEquals(listOf("Hard Rock"), LibraryIndex.genres("79"))
        assertEquals(listOf("Eurodisco"), LibraryIndex.genres("(4)Eurodisco"))
        assertEquals(emptyList<String>(), LibraryIndex.genres(" "))
        assertEquals(listOf("Bach, Johann Sebastian", "Busoni"), LibraryIndex.composers("Bach, Johann Sebastian; Busoni"))
        assertEquals(listOf("Lennon", "McCartney"), LibraryIndex.composers("Lennon / McCartney"))
    }

    @Test fun groupsByGenre() {
        val tracks = listOf(
            t("a", track = 1).copy(genre = "Rock"), t("b", track = 2).copy(genre = "rock; Pop"),
            t("c", artist = "Abba", album = "Gold").copy(genre = "Pop"), t("d", album = "90125"),
        )
        val g = LibraryIndex.genres(LibraryIndex.albums(tracks))
        assertEquals(listOf("Pop", "Rock"), g.map { it.name })
        // Only the songs that have it, under their album's own key.
        assertEquals(listOf("c", "b"), g[0].albums.flatMap { it.tracks }.map { it.title })
        assertEquals(LibraryIndex.albumKey(tracks[1]), g[0].albums[1].key)
        assertEquals(2, g[1].trackCount)
    }

    @Test fun sorts() {
        val tracks = listOf(
            t("Zebra", artist = "Abba", album = "Gold", year = 1992, track = 1), t("Apple", artist = "Abba", album = "Gold", year = 1992, track = 2),
            t("Mango", artist = "Yes", album = "Close", year = 1972), t("Kiwi", artist = "Cream", album = "Wheels", year = 0),
        )
        val day = 24 * 3_600_000L
        val added = mapOf(tracks[0].uri to day, tracks[1].uri to day + 5, tracks[2].uri to 9 * day, tracks[3].uri to 3 * day)
        fun songs(s: LibrarySort) = LibraryIndex.sortTracks(tracks, s) { added[it] ?: 0 }.map { it.title }
        assertEquals(listOf("Apple", "Kiwi", "Mango", "Zebra"), songs(LibrarySort.TITLE))
        assertEquals(listOf("Zebra", "Apple", "Kiwi", "Mango"), songs(LibrarySort.ARTIST))
        assertEquals(listOf("Zebra", "Apple", "Mango", "Kiwi"), songs(LibrarySort.YEAR))
        assertEquals(listOf("Mango", "Kiwi", "Zebra", "Apple"), songs(LibrarySort.ADDED))
        fun albums(s: LibrarySort) = LibraryIndex.sortAlbums(LibraryIndex.albums(tracks), s) { added[it] ?: 0 }.map { it.title }
        assertEquals(listOf("Gold", "Wheels", "Close"), albums(LibrarySort.ARTIST))
        assertEquals(listOf("Close", "Gold", "Wheels"), albums(LibrarySort.TITLE))
        assertEquals(listOf("Gold", "Close", "Wheels"), albums(LibrarySort.YEAR))
        assertEquals(listOf("Close", "Wheels", "Gold"), albums(LibrarySort.ADDED))
        assertEquals(LibrarySort.YEAR, LibrarySort.of("year", LibrarySort.TITLE)); assertEquals(LibrarySort.TITLE, LibrarySort.of("x", LibrarySort.TITLE))
    }
}
