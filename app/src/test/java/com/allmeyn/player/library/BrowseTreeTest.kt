package com.allmeyn.player.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseTreeTest {
    private fun t(title: String, artist: String, album: String, track: Int) = Track(
        uri = "content://x/$artist/$album/$title.flac", root = "content://root", folder = "$artist/$album", fileName = "$title.flac",
        title = title, artist = artist, album = album, albumArtist = "", trackNo = track, discNo = 0, year = 1987,
        durationMs = 1000, format = "FLAC", sampleRate = 44100, bits = 16, art = "", modified = 0, size = 0,
    )

    private val tracks = listOf(
        t("Shoot High Aim Low", "Yes", "Big Generator", 2),
        t("Rhythm Of Love", "Yes", "Big Generator", 1),
        t("Owner Of A Lonely Heart", "Yes", "90125", 1),
        t("Holy Lamb", "Yes", "Big Generator", 3),
        t("Urgent", "Foreigner", "4", 1),
    )
    private val albums = LibraryIndex.albums(tracks)
    private val lib = BrowseTree.Library(
        tracks, albums, LibraryIndex.artists(albums),
        listOf(Playlist("p1", "Drive", listOf(tracks[4].uri, "content://gone", tracks[2].uri))),
    )

    @Test fun rootHasTheFourLists() {
        val root = BrowseTree.children(lib, BrowseTree.ROOT)!!
        assertEquals(listOf("Albums", "Artists", "Playlists", "Songs"), root.map { it.title })
        assertTrue(root.all { it.browsable && !it.playable })
    }

    @Test fun albumsOpenToTheirSongsInOrder() {
        val bigGen = BrowseTree.children(lib, BrowseTree.ALBUMS)!!.first { it.title == "Big Generator" }
        assertTrue(bigGen.browsable && bigGen.playable)
        assertEquals(listOf("Rhythm Of Love", "Shoot High Aim Low", "Holy Lamb"), BrowseTree.children(lib, bigGen.id)!!.map { it.title })
    }

    @Test fun pickingASongPlaysItsAlbumFromThere() {
        val bigGen = BrowseTree.children(lib, BrowseTree.ALBUMS)!!.first { it.title == "Big Generator" }
        val song = BrowseTree.children(lib, bigGen.id)!![1]
        val (queue, at) = BrowseTree.queueFor(lib, song.id)!!
        assertEquals(3, queue.size)
        assertEquals("Shoot High Aim Low", queue[at].title)
        assertTrue(BrowseTree.isSong(song.id))
        // Picking the album itself plays it from the start.
        assertEquals(0, BrowseTree.queueFor(lib, bigGen.id)!!.second)
    }

    @Test fun artistsOpenToAlbums() {
        val yes = BrowseTree.children(lib, BrowseTree.ARTISTS)!!.first { it.title == "Yes" }
        assertEquals("2 albums", yes.subtitle)
        assertEquals(setOf("Big Generator", "90125"), BrowseTree.children(lib, yes.id)!!.map { it.title }.toSet())
        assertNull(BrowseTree.queueFor(lib, yes.id))  // browse only
    }

    @Test fun playlistsSkipMissingSongs() {
        val drive = BrowseTree.children(lib, BrowseTree.PLAYLISTS)!!.single()
        assertEquals(listOf("Urgent", "Owner Of A Lonely Heart"), BrowseTree.children(lib, drive.id)!!.map { it.title })
    }

    @Test fun itemsAreFoundByIdAndUnknownIdsAreNot() {
        val song = BrowseTree.children(lib, BrowseTree.SONGS)!!.first()
        assertEquals(song, BrowseTree.item(lib, song.id))
        assertNotNull(BrowseTree.item(lib, BrowseTree.ALBUMS))
        assertNull(BrowseTree.children(lib, "album:nonsense"))
        assertNull(BrowseTree.item(lib, "whatever"))
    }

    @Test fun voiceSearchPrefersAlbumThenArtistThenSongs() {
        assertEquals(3, BrowseTree.playFromSearch(lib, "big generator").size)
        assertEquals(4, BrowseTree.playFromSearch(lib, "yes").size)  // the artist's songs
        assertEquals("Urgent", BrowseTree.playFromSearch(lib, "urgent").first().title)
        assertEquals(tracks.size, BrowseTree.playFromSearch(lib, "").size)  // "play music"
        assertTrue(BrowseTree.playFromSearch(lib, "zeppelin").isEmpty())
    }
}
