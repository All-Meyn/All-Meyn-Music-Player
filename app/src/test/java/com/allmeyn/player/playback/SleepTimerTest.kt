package com.allmeyn.player.playback

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepTimerTest {
    private var now = 1_000L
    private val before = SleepTimer.clock
    init { SleepTimer.clock = { now } }
    @After fun done() { SleepTimer.cancel(); SleepTimer.clock = before }

    @Test fun countsDown() {
        SleepTimer.start(30)
        val s = SleepTimer.state.value!!
        assertEquals("Sleep in 30:00", SleepTimer.label(s))
        assertEquals(SleepTimer.Step.WAIT, SleepTimer.step(SleepTimer.remainingMs(s)!!))
        now += 30 * 60_000L - 5_000
        assertEquals("Sleep in 0:05", SleepTimer.label(s))
        assertEquals(SleepTimer.Step.FADE, SleepTimer.step(SleepTimer.remainingMs(s)!!))
        now += 5_000
        assertEquals(SleepTimer.Step.PAUSE, SleepTimer.step(SleepTimer.remainingMs(s)!!))
        // Ended hours ago while the phone slept, paused: must not pause what plays now.
        now += 6 * 3_600_000L
        assertEquals(SleepTimer.Step.OVER, SleepTimer.step(SleepTimer.remainingMs(s)!!))
        assertEquals("Sleep in 0:00", SleepTimer.label(s))
    }

    @Test fun endOfSongAndOff() {
        SleepTimer.atSongEnd()
        assertNull(SleepTimer.remainingMs(SleepTimer.state.value!!))
        assertEquals("Sleep after this song", SleepTimer.label(SleepTimer.state.value))
        SleepTimer.cancel()
        assertEquals("Sleep timer", SleepTimer.label(SleepTimer.state.value))
    }
}
