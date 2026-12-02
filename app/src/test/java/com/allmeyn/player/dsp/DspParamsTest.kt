package com.allmeyn.player.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DspParamsTest {
    @Test fun clampsAndFixesOrder() {
        val p = DspParams(expansionPercent = -80f, transitionDb = 5f, impactReleaseMs = 1f, volumeDb = 30f,
            presencePercent = 150f, detailPercent = -5f, airPercent = 101f,
            order = listOf(DspProcessor.IMPACT, DspProcessor.IMPACT)).sanitized()
        assertEquals(-50f, p.expansionPercent)
        assertEquals(0f, p.transitionDb)
        assertEquals(25f, p.impactReleaseMs)
        assertEquals(10f, p.volumeDb)
        assertEquals(100f, p.presencePercent)
        assertEquals(0f, p.detailPercent)
        assertEquals(100f, p.airPercent)
        assertEquals(DspParams.CHAIN, p.order)
    }

    // The chain runs in one fixed order (user's choice): any saved or asked-for order is replaced.
    @Test fun theChainOrderIsFixed() {
        val fixed = listOf(DspProcessor.VOCAL, DspProcessor.BASS, DspProcessor.IMPACT, DspProcessor.COMPANDER)
        assertEquals(fixed, DspParams.CHAIN)
        assertEquals(fixed, DspParams().order)
        for (asked in listOf(
            listOf(DspProcessor.BASS, DspProcessor.IMPACT, DspProcessor.COMPANDER),
            listOf(DspProcessor.COMPANDER, DspProcessor.VOCAL, DspProcessor.IMPACT, DspProcessor.BASS),
            emptyList(),
        )) assertEquals(fixed, DspParams(order = asked).sanitized().order)
        assertArrayEquals(intArrayOf(3, 1, 2, 0), DspParams().sanitized().toNativeOrder())
    }

    // Settings → Sound lists what's actually on, in chain order.
    @Test fun processorsOn() {
        assertEquals(listOf(DspProcessor.COMPANDER), DspParams(companderOn = true).processorsOn)
        assertEquals(listOf(DspProcessor.VOCAL, DspProcessor.IMPACT, DspProcessor.COMPANDER),
            DspParams(companderOn = true, impactOn = true, vocalOn = true).processorsOn)
        assertEquals(emptyList<DspProcessor>(), DspParams(companderOn = false).processorsOn)
    }

    @Test fun processesOnlyWhenOnAndSomethingToDo() {
        assertFalse(DspParams(enabled = false).processes)
        assertFalse(DspParams(enabled = true, companderOn = false, bassOn = false, impactOn = false).processes)
        assertTrue(DspParams(enabled = true, companderOn = false, volumeDb = -3f).processes)
        assertTrue(DspParams(enabled = true, companderOn = false, vocalOn = true).processes)
        assertFalse(DspParams(enabled = false, vocalOn = true).processes)
        assertTrue(DspParams(enabled = true).processes) // compressor/expander on by default
    }

    @Test fun nativeLayout() {
        val p = DspParams(enabled = true, companderOn = true, expansionPercent = -20f, transitionDb = -25f, hfTransitionDb = 2f,
            bassOn = false, bassPercent = 40f, bassTransitionDb = -18f, impactOn = true, impactPercent = 75f,
            impactReleaseMs = 300f, volumeDb = -2f, softClip = true,
            vocalOn = true, presencePercent = 60f, detailPercent = 30f, airPercent = 10f,
            order = listOf(DspProcessor.VOCAL, DspProcessor.BASS, DspProcessor.IMPACT, DspProcessor.COMPANDER))
        // The 16 processor values, then the headphone EQ (off, 0 dB preamp, no filters).
        assertArrayEquals(floatArrayOf(1f, -20f, -25f, 2f, 0f, 40f, -18f, 1f, 75f, 300f, -2f, 1f, 1f, 60f, 30f, 10f, 0f, 0f, 0f, 0f), p.toNativeValues(), 0f)
        assertArrayEquals(intArrayOf(3, 1, 2, 0), p.toNativeOrder())
    }

    // The Restoration Engine's switch goes into the values: with it off, its processors, Volume
    // and Soft Clip are sent as off (the engines have no master switch of their own).
    @Test fun restorationSwitchGatesItsProcessorsOnly() {
        val on = DspParams(enabled = true, companderOn = true, bassOn = true, impactOn = true, vocalOn = true, volumeDb = -2f, softClip = true)
        val off = on.copy(enabled = false).toNativeValues()
        for (i in listOf(0, 4, 7, 10, 11, 12)) assertEquals("value $i", 0f, off[i])
        assertEquals(-20f, off[2])  // settings themselves are kept
        assertEquals(1f, on.toNativeValues()[0])
        assertEquals(-2f, on.toNativeValues()[10])
    }

    // The EQs work without the Restoration Engine.
    @Test fun eqWorksWithTheEngineOff() {
        val eq = EqProfile("x", 0f, listOf(EqBand(EqFilterType.PEAK, 1000f, 3f, 1f)))
        val p = DspParams(enabled = false, eqOn = true, eq = eq)
        assertTrue(p.processes)
        assertFalse(p.restorationActive)
        assertEquals(1f, p.toNativeValues()[16])
        assertTrue(DspParams(enabled = false, convOn = true, conv = ConvolutionFilter(ConvKind.GRAPHIC, "g", graphic = listOf(GraphicPoint(20f, 0f), GraphicPoint(2e4f, 1f)))).processes)
        assertFalse(DspParams(enabled = false, eqOn = true).processes)  // on, but nothing to do
    }

    // Settings saved when one master switch gated everything: nothing that was silent starts playing.
    @Test fun migrationFromTheSharedMaster() {
        val eq = EqProfile("x", 0f, listOf(EqBand(EqFilterType.PEAK, 1000f, 3f, 1f)))
        val wasOff = DspParams(enabled = false, eqOn = true, eq = eq, convOn = true)
        assertFalse(wasOff.fromSharedMaster().eqOn)
        assertFalse(wasOff.fromSharedMaster().convOn)
        assertEquals(eq, wasOff.fromSharedMaster().eq)  // the EQ itself is kept
        val wasOn = wasOff.copy(enabled = true)
        assertEquals(wasOn, wasOn.fromSharedMaster())
    }

    @Test fun ratioLabel() {
        assertEquals("1:1.25", DspParams(expansionPercent = 25f).ratioLabel)
        assertEquals("1:1.00", DspParams(expansionPercent = 0f).ratioLabel)
        assertEquals("2.00:1", DspParams(expansionPercent = -50f).ratioLabel)
    }

    @Test fun metersLayout() {
        val m = DspMeters.from(FloatArray(NativeDsp.METER_COUNT) { it.toFloat() })
        assertArrayEquals(floatArrayOf(0f, 1f, 2f, 3f), m.companderDb, 0f)
        assertEquals(4f, m.bassDb)
        assertArrayEquals(floatArrayOf(5f, 6f, 7f, 8f), m.impactDb, 0f)
        assertEquals(9f, m.outputPeak)
        assertEquals(10f, m.vocalDb)
        assertEquals(11f, m.airCutoffHz)
    }

    // These labels once used a format string containing "% (", which crashed the DSP screen.
    @Test fun labelsFormat() {
        assertEquals("50 % (ratio 1:1.25 below 150 Hz)", DspParams(bassPercent = 50f).bassLabel)
        assertEquals("100 % (ratio 1:1.50 below 150 Hz)", DspParams(bassPercent = 100f).bassLabel)
        assertEquals("50 % (up to +6 dB)", DspParams(impactPercent = 50f).impactLabel)
        assertEquals("0 % (up to +0 dB)", DspParams(impactPercent = 0f).impactLabel)
    }
}
