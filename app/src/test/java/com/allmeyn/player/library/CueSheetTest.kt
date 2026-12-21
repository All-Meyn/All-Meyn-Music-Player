package com.allmeyn.player.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CueSheetTest {
    private val cue = """
        REM GENRE Rock
        REM DATE 1985
        REM DISCNUMBER 1
        PERFORMER "Dire Straits"
        TITLE "Brothers in Arms"
        FILE "Brothers in Arms.wav" WAVE
          TRACK 01 AUDIO
            TITLE "So Far Away"
            INDEX 01 00:00:00
          TRACK 02 AUDIO
            TITLE "Money for Nothing"
            PERFORMER "Dire Straits feat. Sting"
            FLAGS DCP PRE
            INDEX 00 05:10:00
            INDEX 01 05:12:37
          TRACK 03 AUDIO
            TITLE "Walk of Life"
            INDEX 01 13:38:00
    """.trimIndent()

    private val image = Track("content://m/1", "", "", "Brothers in Arms.flac", "Image", "Tag Artist", "Tag Album", "", 0, 0, 0, 20 * 60_000L, "FLAC", 44100, 16, "art.jpg", 5, 6)

    @Test fun parsesTracks() {
        val s = CueSheet.parse(cue)
        assertEquals("Brothers in Arms", s.title)
        assertEquals(1985, s.year)
        val t = s.files.single().tracks
        assertEquals(listOf(1, 2, 3), t.map { it.number })
        assertEquals(5 * 60_000L + 12_000 + 37 * 1000 / 75, t[1].startMs)  // INDEX 01, not the pre-gap
        assertTrue(t[1].preEmphasis)
        assertFalse(t[0].preEmphasis)
    }

    @Test fun splitsTheImage() {
        val tracks = CueSheet.tracksFor(image, CueSheet.parse(cue))!!  // (a sheet made for the WAV finds the FLAC)
        assertEquals(3, tracks.size)
        val money = tracks[1]
        assertEquals("Money for Nothing", money.title)
        assertEquals("Dire Straits feat. Sting", money.artist)
        assertEquals("Dire Straits", tracks[0].artist)
        assertEquals("Brothers in Arms", money.album)
        assertEquals(1985, money.year)
        assertTrue(money.preEmphasis)
        val ref = money.cue!!
        assertEquals("content://m/1", ref.fileUri)
        assertEquals(tracks[1].cue!!.startMs, ref.startMs)
        assertEquals(13 * 60_000L + 38_000, ref.endMs)
        assertEquals(0L, tracks[2].cue!!.endMs)                    // the last: to the file's end
        assertEquals(20 * 60_000L - (13 * 60_000L + 38_000), tracks[2].durationMs)
        assertEquals("content://m/1", money.fileUri)
        assertEquals("art.jpg", money.art)
    }

    @Test fun onlySplitsImages() {
        val oneEach = "FILE \"01.flac\" WAVE\n TRACK 01 AUDIO\n  INDEX 01 00:00:00\nFILE \"02.flac\" WAVE\n TRACK 02 AUDIO\n  INDEX 01 00:00:00\n"
        assertNull(CueSheet.tracksFor(image.copy(fileName = "01.flac"), CueSheet.parse(oneEach)))
        assertNull(CueSheet.tracksFor(image.copy(fileName = "Other.flac"), CueSheet.parse(cue)))
        assertNull(CueRef.parse("C:/Music/a #1.flac"))
        assertEquals(CueRef("C:/x|y", 2, 10, 20), CueRef.parse(CueRef("C:/x|y", 2, 10, 20).uri))
    }

    @Test fun decodesLegacyText() {
        assertEquals("Café", CueSheet.decode("Café".toByteArray(Charsets.UTF_8)))
        assertEquals("Café", CueSheet.decode(byteArrayOf(0x43, 0x61, 0x66, 0xE9.toByte())))  // Windows-1252
    }

    @Test fun workHeadings() {
        val sym = { n: Int, w: String -> image.copy(uri = "u$n", trackNo = n, work = w) }
        val album = listOf(sym(1, "Symphony No. 6"), sym(2, "Symphony No. 6"), sym(3, "Egmont Overture"), sym(4, ""))
        assertEquals(listOf("Symphony No. 6", null, "Egmont Overture", null), album.indices.map { LibraryIndex.workHeading(album, it) })
    }
}
