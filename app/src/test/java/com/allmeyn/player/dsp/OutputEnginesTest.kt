package com.allmeyn.player.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OutputEnginesTest {
    private val dac = OutputId("usb:K7", "USB: K7")
    private val speaker = OutputId("speaker", "Phone\tspeaker")
    private fun file() = File.createTempFile("engines", ".txt").also { it.delete(); it.deleteOnExit() }

    private val onDac = DspParams(
        enabled = true, deepBassOn = true, deepBassPercent = 60f, harshOn = true, volumeDb = -2f, crossfeed = 1, autoPerSong = false,
        limiterOn = false, lowVolumeOn = true, lowVolumePercent = 40f, impactReleaseMs = 120f,
    )

    @Test fun offByDefault() {
        val s = OutputEngineStore(file())
        assertFalse(s.enabled)
        s.remember(dac, onDac)
        assertEquals(DspParams(), s.switchTo(dac, DspParams()))
    }

    @Test fun eachOutputKeepsItsOwn() {
        val f = file()
        val s = OutputEngineStore(f)
        s.setEnabled(true, dac, onDac)
        // A new output starts with what's in use; then it's its own.
        assertEquals(onDac, s.switchTo(speaker, onDac))
        val onSpeaker = onDac.copy(deepBassOn = false, enabled = false)
        s.remember(speaker, onSpeaker)
        // The EQs aren't part of it, nor what's held or the volume of the moment.
        val now = onSpeaker.copy(eqOn = true, convGainDb = 3f, lowVolumeDropDb = 7f)
        assertEquals(onDac.copy(eqOn = true, convGainDb = 3f, lowVolumeDropDb = 7f), s.switchTo(dac, now))
        // From the file, after a restart.
        val again = OutputEngineStore(f)
        assertTrue(again.enabled)
        assertEquals(onDac, again.switchTo(dac, DspParams()))
        assertEquals(onSpeaker, again.switchTo(speaker, onDac))
        // Off: nothing changes with the output any more, but it's kept.
        again.setEnabled(false, dac, onDac)
        assertEquals(onDac, again.switchTo(speaker, onDac))
        again.setEnabled(true, dac, onDac)
        assertEquals(onSpeaker, OutputEngineStore(f).switchTo(speaker, onDac))
    }

    // The boost is each output's own, also with settings per output off.
    @Test fun boost() {
        val f = file()
        val s = OutputEngineStore(f)
        s.setBoost(dac, 0)
        s.setBoost(speaker, 2)
        assertEquals(DspParams(boost = 2), OutputEngineStore(f).switchTo(speaker, DspParams()))
        assertEquals(DspParams(), OutputEngineStore(f).switchTo(dac, DspParams(boost = 2)))
        s.setEnabled(true, dac, onDac)
        assertEquals(onDac, s.switchTo(dac, DspParams(boost = 2)))
        assertEquals(onDac.copy(boost = 2), s.switchTo(speaker, onDac))
        // An older version's file has none; its reader skips the boost's lines (they haven't four parts).
        assertTrue(s.exportText().lines().filter { it.startsWith("boost") }.all { it.split('\t').size == 3 })
        // Import: a new output's comes along, one chosen here stays.
        val b = OutputEngineStore(file())
        b.setBoost(dac, 1)
        s.setBoost(dac, 3)
        b.importText(s.exportText())
        assertEquals(1, b.boost(dac.key)); assertEquals(2, b.boost(speaker.key))
        s.setBoost(speaker, 0)
        assertEquals(0, OutputEngineStore(f).boost(speaker.key))
    }

    @Test fun usualVolume() {
        val f = file()
        val s = OutputEngineStore(f)
        assertNull(s.usualDb(dac.key))
        s.setUsualDb(dac, -12.5f)  // (also with settings per output off)
        s.setEnabled(true, dac, onDac)
        assertEquals(-12.5f, OutputEngineStore(f).usualDb(dac.key)!!, 0f)
        assertEquals(onDac, OutputEngineStore(f).switchTo(dac, DspParams()))
        f.writeText("something else\n")
        assertNull(OutputEngineStore(f).usualDb(dac.key))
    }

    @Test fun exportAndImport() {
        val a = OutputEngineStore(file())
        a.setEnabled(true, dac, onDac)
        a.setUsualDb(dac, -20f)
        val f = file()
        val b = OutputEngineStore(f)
        b.setUsualDb(speaker, -5f)
        b.setUsualDb(dac, -9f)
        b.importText(a.exportText())
        val again = OutputEngineStore(f)
        assertTrue(again.enabled)
        assertEquals(onDac, again.switchTo(dac, DspParams()))
        assertEquals(-9f, again.usualDb(dac.key)!!, 0f)      // this device's own volume stays
        assertEquals(-5f, again.usualDb(speaker.key)!!, 0f)
        b.importText("nonsense")
        assertTrue(b.enabled)
    }
}
