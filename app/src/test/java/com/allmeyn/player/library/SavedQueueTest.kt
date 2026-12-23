package com.allmeyn.player.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedQueueTest {
    private fun song(n: Int, title: String = "Song $n") =
        SavedQueue.song("content://music/$n", title, "Artist", "Album", "Album artist", "/art/$n.jpg", n, 1, 200_000L + n)

    @Test fun roundTrip() {
        val q = SavedQueue(listOf(song(1), song(2, "Tab\there\\and\na new line"), song(3, "")), listOf(2, 0, 1))
        assertEquals(q, SavedQueue.decode(q.encode()))
        val plain = SavedQueue(listOf(song(1), song(1)), null)  // (the same song twice)
        assertEquals(plain, SavedQueue.decode(plain.encode()))
        // A CUE sheet's track keeps its stretch of the file.
        val cue = SavedQueue(listOf(SavedQueue.song(CueRef("content://cd", 3, 1000, 2000).uri, "T", "", "", "", "", 3, 0, 1000)), null)
        assertEquals(1000L, SavedQueue.decode(cue.encode())!!.songs[0].cue!!.startMs)
    }

    @Test fun notAQueue() {
        assertNull(SavedQueue.decode(""))
        assertNull(SavedQueue.decode("something else\nQ\ta"))
        assertNull(SavedQueue.decode(SavedQueue(emptyList(), null).encode()))
    }

    // An order that doesn't fit the songs would crash the player: dropped (shuffled afresh).
    @Test fun damagedOrder() {
        val q = SavedQueue(listOf(song(1), song(2)), null).encode()
        for (bad in listOf("0", "0,0", "0,2", "1,0,2", "x")) assertNull(SavedQueue.decode(q + "P\t$bad\n")!!.order)
        assertEquals(listOf(1, 0), SavedQueue.decode(q + "P\t1,0\n")!!.order)
        // A damaged song line is skipped.
        assertEquals(2, SavedQueue.decode(q + "Q\tonly\n")!!.songs.size)
    }
}
