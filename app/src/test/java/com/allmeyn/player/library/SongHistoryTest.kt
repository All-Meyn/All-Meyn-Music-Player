package com.allmeyn.player.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SongHistoryTest {
    @get:Rule val dir = TemporaryFolder()
    private val day = 24 * 3_600_000L
    private var now = 1_000 * day
    private fun open(file: File = File(dir.root, "h.tsv")) = SongHistory(file) { now }
    private fun song(uri: String, no: Int = 1, album: String = "A", modified: Long = 10 * day) =
        SavedQueue.song(uri, "T$no", "Artist", album, "", "", no, 1, 200_000).copy(modified = modified, fileName = "$no")
    private fun SongHistory.list(l: SmartList, vararg songs: Track) = SongHistory.songs(l, state.value, songs.associateBy { it.uri }).map { it.uri }

    @Test fun savedAndReadBack() {
        val h = open()
        h.setFavorite("content://a%3Ab", true)
        h.played("C:\\Music\\tab\there\n%.flac")
        h.played("C:\\Music\\tab\there\n%.flac")
        h.flush()
        assertEquals(h.state.value, open().state.value)
        assertEquals(2, open().state.value["C:\\Music\\tab\there\n%.flac"]!!.plays)
        // Another file, or a damaged one: starts empty, never crashes.
        val bad = File(dir.root, "bad.tsv").apply { writeText("nonsense\n\t\t") }
        assertTrue(open(bad).state.value.isEmpty())
        val cut = File(dir.root, "cut.tsv").apply { writeText(SongHistory.HEADER + "\nx\t1\t2\t3\t4\ny\t1") }
        assertEquals(setOf("x"), open(cut).state.value.keys)
    }

    @Test fun favorites() {
        val h = open()
        val a = song("a"); val b = song("b")
        h.setFavorite("a", true); now += 1000; h.setFavorite("b", true); h.setFavorite("gone", true)
        assertEquals(listOf("b", "a"), h.list(SmartList.FAVORITES, a, b))  // newest first; not in the library: left out
        h.setFavorite("b", false)
        assertFalse(h.isFavorite("b"))
        assertEquals(listOf("a"), h.list(SmartList.FAVORITES, a, b))
    }

    @Test fun recentlyAdded() {
        val h = open()
        val old = song("old", modified = 5 * day)
        val two = song("two", no = 2, album = "New", modified = 20 * day)
        val one = song("one", no = 1, album = "New", modified = 20 * day)
        h.librarySeen(listOf(old, two, one))  // the first run: the files' own dates
        assertEquals(listOf("one", "two", "old"), h.list(SmartList.RECENTLY_ADDED, old, two, one))
        now += day
        val late = song("late", modified = day)  // an old file, copied over now
        h.librarySeen(listOf(old, two, one, late))
        assertEquals("late", h.list(SmartList.RECENTLY_ADDED, old, two, one, late).first())
        // A rescan changes nothing, also when a favorite was set before the first scan.
        val before = h.state.value
        h.librarySeen(listOf(late, one)); h.librarySeen(emptyList())
        assertEquals(before, h.state.value)
    }

    @Test fun played() {
        val h = open()
        val a = song("a"); val b = song("b")
        h.played("a"); now += 1; h.played("a"); now += 1; h.played("b")
        assertEquals(listOf("b", "a"), h.list(SmartList.RECENTLY_PLAYED, a, b))
        assertEquals(listOf("a", "b"), h.list(SmartList.MOST_PLAYED, a, b))
        assertEquals(emptyList<String>(), h.list(SmartList.FAVORITES, a, b))
    }

    @Test fun whenASongCounts() {
        val c = PlayCounter()
        repeat(29) { assertFalse(c.heard("a", 200_000, 1_000)) }
        assertTrue(c.heard("a", 200_000, 1_000))
        assertFalse(c.heard("a", 200_000, 60_000))  // once each time
        c.start("a")                                // again, on repeat
        repeat(29) { assertFalse(c.heard("a", 200_000, 1_000)) }
        assertFalse(c.heard("b", 200_000, 1_000))   // skipped on: "a" didn't count again
        repeat(4) { assertFalse(c.heard("short", 10_000, 1_000)) }
        assertTrue(c.heard("short", 10_000, 1_000)) // half of a short one
        assertFalse(c.heard("x", 200_000, 3_600_000))  // a gap (the device slept) isn't listening
        assertFalse(c.heard("", 200_000, 60_000))
    }
}
