package com.allmeyn.player.library

import org.junit.Assert.assertEquals
import org.junit.Test

class M3uTest {
    private fun t(folder: String, file: String, artist: String, title: String, seconds: Long = 200, uri: String = "$folder/$file") = Track(
        uri = uri, root = "r", folder = folder, fileName = file, title = title, artist = artist, album = "", albumArtist = "",
        trackNo = 0, discNo = 0, year = 0, durationMs = seconds * 1000, format = "FLAC", sampleRate = 44100, bits = 16, art = "", modified = 0, size = 0,
    )
    private val owner = t("Music/Yes/90125", "01 Owner.flac", "Yes", "Owner")
    private val live = t("Music/Yes/Live", "01 Owner.flac", "Yes", "Owner (Live)")
    private val cafe = t("Music/Caf\u00e9", "Bleu.flac", "Air", "Bleu")
    private val library = listOf(owner, live, cafe)
    private fun find(path: String, title: String = "", seconds: Int = 0) = M3u.match(listOf(M3u.Entry(path, title, seconds)), library).single()

    @Test fun parses() {
        val c = M3u.parse("\uFEFF#EXTM3U\r\n#PLAYLIST: Road trip\r\n#EXTINF:215,Yes - Owner, of a Lonely Heart\r\nD:\\Music\\a.flac\r\n\r\n#EXTVLCOPT:x\r\nb.mp3\r\n#EXTINF:-1,Radio\nc.mp3")
        assertEquals("Road trip", c.name)
        assertEquals(listOf(M3u.Entry("D:\\Music\\a.flac", "Yes - Owner, of a Lonely Heart", 215), M3u.Entry("b.mp3"), M3u.Entry("c.mp3", "Radio")), c.entries)
    }

    @Test fun findsSongsByTheEndOfTheirPath() {
        assertEquals(owner, find("D:\\Stuff\\yes\\90125\\01 owner.FLAC"))
        assertEquals(live, find("/storage/emulated/0/Music/Yes/Live/01 Owner.flac"))
        assertEquals(live, find("../Live/01 Owner.flac"))
        assertEquals(owner, find("01 Owner.flac"))                       // the first of two
        assertEquals(live, find("01 Owner.flac", "Yes - Owner (Live)"))  // its title decides
        assertEquals(cafe, find("file:///C:/Music/Caf%C3%A9/Bleu.flac"))
        assertEquals(cafe, find("Cafe\u0301/Bleu.flac"))                 // an accent written as two characters
        assertEquals(owner, find("X:/90125/01 Owner.wav"))               // converted since
        assertEquals(null, find("X:/Other/01 Owner.wav"))
        assertEquals(cafe, find("X:/elsewhere/track7.mp3", "Air - Bleu"))
        assertEquals(null, find("http://radio.example/stream"))
    }

    @Test fun findsTheTracksOfACdImage() {
        val one = t("Music/CD", "Album.flac", "A", "One", 100, "x|cue|1|0|100000")
        val two = t("Music/CD", "Album.flac", "A", "Two", 150, "x|cue|2|100000|250000")
        val m = M3u.match(listOf(M3u.Entry("CD/Album.flac", "A - Two", 150), M3u.Entry("CD/Album.flac", "", 100)), listOf(one, two))
        assertEquals(listOf(two, one), m)
    }

    @Test fun whatItWritesItFinds() {
        val list = listOf(cafe, live, owner, cafe)
        val text = M3u.write("My\nlist", list) { "/storage/emulated/0/${it.folder}/${it.fileName}" }
        val c = M3u.parse(text)
        assertEquals("My list", c.name)
        assertEquals(list, M3u.match(c.entries, library))
        assertEquals("#EXTINF:200,Air - Bleu", text.lines()[2])
    }

    @Test fun names() {
        assertEquals("AC_DC_ best_.m3u8", M3u.fileName("AC/DC: best?"))
        assertEquals("Playlist.m3u8", M3u.fileName(" . "))
        assertEquals("Imported \"a\": 2 of 3 songs. 1 not in this library.", M3u.report("a", 2, 3))
    }
}
