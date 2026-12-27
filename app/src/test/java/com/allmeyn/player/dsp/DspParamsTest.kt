package com.allmeyn.player.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DspParamsTest {
    // Every Restoration Engine stage off (the defaults turn most of them on).
    private val none = DspParams(companderOn = false, bassOn = false, impactOn = false, vocalOn = false, declipOn = false, preGainDb = 0f)

    @Test fun clampsAndFixesOrder() {
        val p = DspParams(expansionPercent = -80f, transitionDb = 20f, impactReleaseMs = 1f, volumeDb = 30f,
            presencePercent = 150f, detailPercent = -5f, airPercent = 101f,
            order = listOf(DspProcessor.IMPACT, DspProcessor.IMPACT)).sanitized()
        assertEquals(-50f, p.expansionPercent)
        assertEquals(12f, p.transitionDb)  // an offset from the song's average now: -12..+12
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
        assertEquals(listOf(DspProcessor.COMPANDER), none.copy(companderOn = true).processorsOn)
        assertEquals(listOf(DspProcessor.VOCAL, DspProcessor.IMPACT, DspProcessor.COMPANDER),
            none.copy(companderOn = true, impactOn = true, vocalOn = true).processorsOn)
        assertEquals(emptyList<DspProcessor>(), none.processorsOn)
    }

    @Test fun processesOnlyWhenOnAndSomethingToDo() {
        assertFalse(DspParams(enabled = false).processes)
        assertFalse(none.copy(enabled = true).processes)
        assertTrue(none.copy(enabled = true, preGainDb = -6f).processes)  // Pre-gain alone changes the level
        assertTrue(none.copy(enabled = true, volumeDb = -3f).processes)
        assertTrue(none.copy(enabled = true, vocalOn = true).processes)
        assertFalse(DspParams(enabled = false, vocalOn = true).processes)
        assertTrue(DspParams(enabled = true).processes) // stages on by default
    }

    @Test fun nativeLayout() {
        val p = DspParams(enabled = true, companderOn = true, expansionPercent = -20f, transitionDb = -25f, hfTransitionDb = 2f,
            bassOn = false, bassPercent = 40f, bassTransitionDb = -18f, impactOn = true, impactPercent = 75f,
            impactReleaseMs = 300f, volumeDb = -2f, limiterOn = true, declipOn = true,
            vocalOn = true, presencePercent = 60f, detailPercent = 30f, airPercent = 10f,
            order = listOf(DspProcessor.VOCAL, DspProcessor.BASS, DspProcessor.IMPACT, DspProcessor.COMPANDER))
        // The 16 processor values, the headphone EQ (off, 0 dB preamp, no filters), convolution off, De-clipper on, Pre-gain, compare off, rebuilding, Gentle, crossfeed, changes, de-emphasis, Deep Bass off at 75 %, Harshness Control off at 50 %.
        assertArrayEquals(floatArrayOf(1f, -20f, -25f, 2f, 0f, 40f, -18f, 1f, 75f, 300f, -2f, 1f, 1f, 60f, 30f, 10f, 0f, 0f, 0f, 0f, 1f, -8f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 75f, 0f, 50f, 0f), p.toNativeValues(), 0f)
        assertEquals(1f, p.copy(compare = true).toNativeValues().let { it[it.size - 11] })
        assertArrayEquals(intArrayOf(3, 1, 2, 0), p.toNativeOrder())
    }

    // The Restoration Engine's switch goes into the values: with it off, the De-clipper, its
    // processors and Volume are sent as off (the engines have no master switch of their own).
    // The limiter isn't gated: it guards the EQs too.
    @Test fun restorationSwitchGatesItsProcessorsOnly() {
        val on = DspParams(enabled = true, declipOn = true, companderOn = true, bassOn = true, impactOn = true, vocalOn = true, volumeDb = -2f, limiterOn = true, transitionDb = -4f, compare = true)
        val off = on.copy(enabled = false).toNativeValues()
        for (i in listOf(0, 4, 7, 10, 12, off.size - 13, off.size - 12, off.size - 11)) assertEquals("value $i", 0f, off[i])
        assertEquals(1f, off[11])
        assertEquals(1f, on.toNativeValues().let { it[it.size - 13] })  // De-clipper
        assertEquals(-8f, on.toNativeValues().let { it[it.size - 12] })  // Pre-gain (0 when off, above)
        assertEquals(1f, on.toNativeValues().let { it[it.size - 11] })   // hold-to-compare (0 when off, above)
        assertEquals(-4f, off[2])  // settings themselves are kept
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

    // The limiter (on by default) never makes untouched audio processed; the De-clipper does.
    @Test fun limiterAloneDoesNotProcess() {
        assertTrue(DspParams().limiterOn)
        assertFalse(none.copy(enabled = true, limiterOn = true).processes)
        assertTrue(none.copy(enabled = true, declipOn = true).processes)
        assertFalse(DspParams(enabled = false, declipOn = true).processes)
        assertEquals(0f, DspParams(limiterOn = false).toNativeValues()[11])
    }

    // Pre-gain: -8 dB by default (measured on the user's songs: the limiter then almost never has
    // to act), -12..0 dB.
    @Test fun preGain() {
        assertEquals(-8f, DspParams().preGainDb)
        assertEquals(-12f, DspParams(preGainDb = -20f).sanitized().preGainDb)
        assertEquals(0f, DspParams(preGainDb = 3f).sanitized().preGainDb)
    }

    // Settings → Sound: the De-clipper first, then the processors on.
    @Test fun stagesOn() {
        assertEquals(listOf("De-clipper", "Compressor / Expander"), none.copy(declipOn = true, companderOn = true, autoPerSong = false).stagesOn)
        assertEquals(listOf("Compressor / Expander"), none.copy(companderOn = true, autoPerSong = false).stagesOn)
        // Auto settings per song decide about Bass Restoration themselves; an Amount of 0 keeps it off.
        assertEquals(listOf("Bass Restoration (Auto)", "Compressor / Expander"), none.copy(companderOn = true).stagesOn)
        assertEquals(listOf("Compressor / Expander"), none.copy(companderOn = true, bassPercent = 0f).stagesOn)
    }

    // Transition and Bass Transition are offsets from each band's average in the song (default 0).
    @Test fun transitionsFollowTheSong() {
        assertEquals(0f, DspParams().transitionDb)
        assertEquals(0f, DspParams().bassTransitionDb)
        assertEquals(-12f, DspParams(bassTransitionDb = -20f).sanitized().bassTransitionDb)
    }

    // Defaults tuned on the user's songs (Separate Ways, The Heat Goes On, I Think I'm Paranoid,
    // Magic Theater, Cellular City, Urgent, Reflections, a symphony MP3); Bass Restoration off and
    // Air 5 % after the user heard less bass and more treble at Bass 25 % / Air 10 %.
    @Test fun tunedDefaults() {
        val d = DspParams()
        assertEquals(listOf(true, false, true, true), listOf(d.companderOn, d.bassOn, d.impactOn, d.vocalOn))
        assertEquals(listOf(50f, 25f, 30f, 50f, 25f, 5f), listOf(d.expansionPercent, d.bassPercent, d.impactPercent, d.presencePercent, d.detailPercent, d.airPercent))
        assertFalse(d.declipOn)
        assertFalse(d.enabled)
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
        assertEquals(12f, m.declipPerSecond)
        assertEquals(13f, m.limiterDb)
        assertEquals(14f, m.restoreAmount)
        assertEquals(15f, m.compareDb)
        assertEquals(1f, DspMeters.from(FloatArray(14)).restoreAmount)  // an older layout: full
    }

    @Test fun compareMeterAndLabel() {
        assertEquals(-7.5f, DspMeters.from(FloatArray(16).also { it[15] = -7.5f }).compareDb)
        assertEquals(0f, DspMeters.from(FloatArray(15)).compareDb)  // an older layout
        assertEquals("Playing the original, turned down 7.5 dB to match", compareLabel(-7.5f))
        assertEquals("Playing the original, turned up 1.2 dB to match", compareLabel(1.2f))
        assertEquals("Playing the original, at the same loudness", compareLabel(0.01f))
        assertFalse(DspParams(compare = true).toNativeValues().let { it[it.size - 11] } != 0f)  // engine off: no compare
    }

    // The dynamics rating: Gentle goes last, only with auto settings per song on; saved separately.
    @Test fun gentleRating() {
        val p = DspParams(enabled = true, gentleRating = true)
        assertEquals(1f, p.toNativeValues().let { it[it.size - 9] })
        assertEquals(0f, p.copy(autoPerSong = false).toNativeValues().let { it[it.size - 9] })
        assertEquals(0f, DspParams(enabled = true).toNativeValues().let { it[it.size - 9] })  // Standard by default
        assertEquals(DspParams(enabled = true).sanitized().gentleRating, false)
    }

    // Crossfeed (with or without the engine) and the hold buttons: compare with anything processing,
    // the changes only with the engine (and not while comparing).
    @Test fun crossfeedAndHolds() {
        val xf = DspParams(crossfeed = 2)
        assertTrue(xf.processes)
        assertEquals(2f, xf.toNativeValues().let { it[it.size - 8] })
        assertEquals(1f, xf.copy(compare = true).toNativeValues().let { it[it.size - 11] })  // compare: the EQs and crossfeed too
        assertEquals(0f, DspParams(compare = true).toNativeValues().let { it[it.size - 11] })  // nothing processing: nothing to compare
        assertEquals(0f, xf.copy(delta = true).toNativeValues().let { it[it.size - 7] })                      // the engine is off: no changes
        val on = DspParams(enabled = true, delta = true)
        assertEquals(1f, on.toNativeValues().let { it[it.size - 7] })
        assertEquals(0f, on.copy(compare = true).toNativeValues().let { it[it.size - 7] })                    // compare wins
        assertEquals(on.copy(delta = false), on.unheld)
        assertEquals(3, DspParams(crossfeed = 9).sanitized().crossfeed)
        assertEquals("Medium", CROSSFEED_LEVELS[2])
    }

    // A pre-emphasised song: the value before Deep Bass's two, whatever the settings.
    @Test fun deemphasisValue() {
        assertEquals(1f, DspParams().toNativeValues(deemphasis = true).let { it[it.size - 6] })
        assertEquals(0f, DspParams(enabled = true).toNativeValues().let { it[it.size - 6] })
    }

    // De-clipper Auto: the stage runs for every song (same delay), and rebuilds only songs found clipped.
    @Test fun declipAuto() {
        val auto = DspParams(enabled = true, declipAuto = true)
        val v = auto.toNativeValues()
        assertEquals(1f, v[v.size - 13])                               // the stage runs
        assertEquals(0f, v[v.size - 10])                               // ...rebuilding nothing
        assertEquals(1f, auto.toNativeValues(songClipped = true).let { it[it.size - 10] })  // ...except in a clipped song
        assertEquals(1f, DspParams(enabled = true, declipOn = true).toNativeValues().let { it[it.size - 10] })  // on: always
        assertTrue(auto.restorationActive)
        assertEquals(listOf("De-clipper (Auto)"), auto.copy(companderOn = false, impactOn = false, vocalOn = false, autoPerSong = false).stagesOn)
        assertEquals(0f, auto.copy(enabled = false).toNativeValues().let { it[it.size - 13] })  // engine off
    }

    @Test fun songAnalysisRemembered() {
        val a = SongAnalysis(1234L, 5678L, 200f, 2.5f, floatArrayOf(13f, -20f, 4f, 0.9f, 0.8f), 0.5f,
            effectsKey = 42, effects = floatArrayOf(1f, 0.2f, -0.1f, -0.5f, 0.8f, 0.9f))
        val (key, back) = SongAnalysis.fromLine(a.toLine("content://media/1"))!!
        assertEquals("content://media/1", key)
        assertEquals(a, back)
        assertTrue(a.clipped)
        assertFalse(a.copy(clipsPerSecond = 0.2f).clipped)
        assertEquals(null, SongAnalysis.fromLine("broken\tline"))
        assertEquals(a.copy(opening = null), SongAnalysis.fromLine(a.copy(opening = null).toLine("k"))!!.second)
        assertEquals(a.copy(effects = null), SongAnalysis.fromLine(a.copy(effects = null).toLine("k"))!!.second)
        // The limiter level counts only for the settings and gain it was measured with.
        val p = DspParams(enabled = true)
        val values = p.toNativeValues()
        val order = p.toNativeOrder()
        val held = a.copy(holdKey = SongAnalysis.holdKey(values, order, 0.5f), holdDb = -1.2f)
        assertEquals(-1.2f, held.holdFor(values, order, 0.5f))
        assertEquals(null, held.holdFor(p.copy(impactPercent = 40f).toNativeValues(), order, 0.5f))
        assertEquals(null, held.holdFor(values, order, 1f))
        assertEquals(null, a.holdFor(values, order, 0.5f))  // never measured
    }

    // Auto settings per song: the sliders corrected for the effects measured at those sliders.
    @Test fun autoProfile() {
        val base = DspParams(enabled = true)  // Dynamics 50, Impact 30, Presence 50, Air 5
        fun at(e: FloatArray) = SongAnalysis(1, 1, 60f, 0f, null, 1f, effectsKey = 3, effects = e)  // (3: without Bass Restoration)
        //                         hi    sub   pres  top   lra   restore
        val calm = floatArrayOf(0.8f, 0.0f, 0.0f, -0.2f, 1.0f, 1.0f)
        val p = AutoProfile.apply(base, at(calm))
        assertEquals(40f, p.expansionPercent, 0.01f); assertEquals(30f, p.impactPercent, 0.01f)  // (Dynamics: 40 at most)
        assertEquals(50f, p.presencePercent, 0.01f); assertEquals(5f, p.airPercent, 0.01f)  // on target: as set
        // Sharper cymbals (+1.6 dB): Dynamics and Impact halved.
        val sharp = AutoProfile.apply(base, at(floatArrayOf(1.6f, 0f, 0f, -0.2f, 1f, 1f)))
        assertEquals(25f, sharp.expansionPercent, 0.01f); assertEquals(15f, sharp.impactPercent, 0.01f)
        // Never past the limits, either way.
        assertEquals(10.5f, AutoProfile.apply(base, at(floatArrayOf(9f, 0f, 0f, -0.2f, 1f, 1f))).impactPercent, 0.01f)  // (x 0.35 at most)
        assertEquals(40f, AutoProfile.apply(base, at(floatArrayOf(0.01f, 0f, 0f, -0.2f, 1f, 1f))).expansionPercent, 0.01f)
        assertEquals(39f, AutoProfile.apply(base.copy(expansionPercent = 30f), at(floatArrayOf(0.01f, 0f, 0f, -0.2f, 1f, 1f))).expansionPercent, 0.01f)
        // Sub-bass lifted 0.8 dB: Impact halved again.
        assertEquals(15f, AutoProfile.apply(base, at(floatArrayOf(0.8f, 0.8f, 0f, -0.2f, 1f, 1f))).impactPercent, 0.01f)
        // No loudness range gained in a song being restored: gentle Dynamics; not for an already dynamic song.
        assertEquals(20f, AutoProfile.apply(base, at(floatArrayOf(0.8f, 0f, 0f, -0.2f, 0.1f, 0.9f))).expansionPercent, 0.01f)
        assertEquals(40f, AutoProfile.apply(base, at(floatArrayOf(0.8f, 0f, 0f, -0.2f, 0.1f, 0.3f))).expansionPercent, 0.01f)
        // Presence band raised 0.5 dB: Presence 20; top octave lost 1 dB: Air 13.
        val tone = AutoProfile.apply(base, at(floatArrayOf(0.8f, 0f, 0.5f, -1.0f, 1f, 1f)))
        assertEquals(20f, tone.presencePercent, 0.01f); assertEquals(13f, tone.airPercent, 0.01f)
        // Compression is left alone; other sliders are corrected the same way (Impact 40 x 0.5).
        assertEquals(-20f, AutoProfile.apply(base.copy(expansionPercent = -20f), at(floatArrayOf(1.6f, 0f, 0f, -0.2f, 1f, 1f))).expansionPercent, 0.01f)
        assertEquals(20f, AutoProfile.apply(base.copy(impactPercent = 40f), at(floatArrayOf(1.6f, 0f, 0f, -0.2f, 1f, 1f))).impactPercent, 0.01f)
        // Effects measured the old way (at the sliders) aren't used: the sliders until measured again.
        assertEquals(base, AutoProfile.apply(base, at(floatArrayOf(1.6f, 0f, 0f, -0.2f, 1f, 1f)).copy(effectsKey = 123)))
        assertEquals("Dynamics 25 % · Impact 15 % · Bass off · Presence 50 % · Air 5 %", AutoProfile.label(sharp))
    }

    // Low-volume listening: 0.53 dB of bass per dB of volume at 100 %, 12 dB at most; last in the native layout.
    @Test fun lowVolume() {
        val p = DspParams(lowVolumeOn = true, lowVolumePercent = 100f, lowVolumeDropDb = 10f)
        assertEquals(5.30f, p.toNativeValues().last(), 0.001f)
        assertEquals(3.975f, p.copy(lowVolumePercent = 75f).toNativeValues().last(), 0.001f)
        assertEquals(12f, p.copy(lowVolumeDropDb = 40f).toNativeValues().last(), 0f)
        assertEquals(0f, p.copy(lowVolumeOn = false).toNativeValues().last(), 0f)
        assertTrue(p.processes); assertTrue(p.copy(lowVolumeDropDb = 0f).processes); assertFalse(p.copy(lowVolumeOn = false).processes)
        assertEquals(0f, p.unheld.lowVolumeDropDb, 0f)  // the volume of the moment is no setting
        assertEquals(100f, p.copy(lowVolumePercent = 300f).sanitized().lowVolumePercent, 0f)
    }

    // Loudness boost: last in the native layout, and only there while it's on (saved limiter levels stay valid).
    @Test fun boost() {
        val off = DspParams(enabled = true)
        val size = off.toNativeValues().size
        assertEquals(listOf(0f, 3f, 6f), (1..3).map { off.copy(boost = it).toNativeValues().also { v -> assertEquals(size + 1, v.size) }.last() })
        // Normal only makes up for Pre-gain: with nothing else on, the music stays untouched.
        assertFalse(DspParams(boost = 1).processes); assertTrue(DspParams(boost = 2).processes); assertFalse(DspParams().processes)
        assertEquals(3, DspParams(boost = 9).sanitized().boost)
    }

    // Harshness Control: off by default, with the engine's switch, last in the native layout and meters.
    @Test fun harshness() {
        val on = DspParams(enabled = true, harshOn = true, harshPercent = 70f)
        assertEquals(listOf(1f, 70f), on.toNativeValues().takeLast(3).take(2))
        assertEquals(listOf(0f, 50f), DspParams(enabled = true).toNativeValues().takeLast(3).take(2))
        assertEquals(0f, on.copy(enabled = false).toNativeValues().let { it[it.size - 3] }, 0f)
        assertEquals("Harshness Control", on.stagesOn.last())
        assertEquals(0f, on.copy(harshPercent = -5f).sanitized().harshPercent, 0f)
        assertTrue(DspParams(enabled = true, preGainDb = 0f, companderOn = false, impactOn = false, vocalOn = false, harshOn = true).restorationActive)
        assertEquals("Nothing sharp right now", harshnessLine(0f))
        assertEquals("Softening a sharp moment: -9 dB", harshnessLine(-9.2f))
        assertEquals(17f, DspMeters.from(FloatArray(NativeDsp.METER_COUNT) { it.toFloat() }).harshDb, 0f)
    }

    // Deep Bass: off by default, with the engine's switch, before Harshness Control in the native layout.
    @Test fun deepBass() {
        val on = DspParams(enabled = true, deepBassOn = true, deepBassPercent = 70f)
        assertEquals(listOf(1f, 70f), on.toNativeValues().takeLast(5).take(2))
        assertEquals(0f, on.copy(enabled = false).toNativeValues().let { it[it.size - 5] }, 0f)
        assertEquals(0f, DspParams(enabled = true).toNativeValues().let { it[it.size - 5] }, 0f)
        assertEquals("Deep Bass", on.stagesOn.last())
        assertFalse("Deep Bass" in DspParams(enabled = true).stagesOn)
        assertEquals(100f, on.copy(deepBassPercent = 140f).sanitized().deepBassPercent, 0f)
        assertEquals("50 % (6 dB under the upper bass)", on.copy(deepBassPercent = 50f).deepBassLabel)
        assertEquals("100 % (as loud as the upper bass)", on.copy(deepBassPercent = 100f).deepBassLabel)
        assertEquals("0 %", on.copy(deepBassPercent = 0f).deepBassLabel)
        assertEquals("Nothing added: no deep bass is missing here", deepBassLine(-60f))
        assertEquals("Adding deep bass, 7 dB under the upper bass", deepBassLine(-6.6f))
        // Meters: its reading is the last.
        val m = DspMeters.from(FloatArray(NativeDsp.METER_COUNT) { it.toFloat() })
        assertEquals(16f, m.deepBassDb, 0f); assertEquals(15f, m.compareDb, 0f)
    }

    // Bass Restoration: as much as costs each song the same bass body; auto switches it on and off.
    @Test fun autoBass() {
        val base = DspParams(enabled = true)  // Bass off, 25 %
        fun e(body: Float, restore: Float = 0.9f) = floatArrayOf(0.8f, 0f, 0f, -0.2f, 1f, restore, body)
        val average = AutoProfile.apply(base, e(-0.18f))
        assertTrue(average.bassOn); assertEquals(25f, average.bassPercent, 0.01f)
        assertEquals(12.5f, AutoProfile.apply(base, e(-0.36f)).bassPercent, 0.01f)  // loses more body: less
        assertEquals(50f, AutoProfile.apply(base, e(-0.05f)).bassPercent, 0.01f)    // hardly any: x 2 at most
        assertEquals(60f, AutoProfile.apply(base.copy(bassPercent = 80f), e(0.1f)).bassPercent, 0.01f)
        assertTrue(AutoProfile.label(average), "Bass 25 %" in AutoProfile.label(average))
        // Already dynamic: off, even with the switch on; the slider is then the setting itself.
        val dynamic = AutoProfile.apply(base.copy(bassOn = true), e(-0.18f, restore = 0.1f))
        assertFalse(dynamic.bassOn); assertEquals(25f, dynamic.bassPercent, 0f)
        assertEquals(40f, AutoProfile.setBass(base, 40f, e(-0.18f, restore = 0.1f)).bassPercent, 0f)
        // Amount 0: off in every song.
        assertFalse(AutoProfile.apply(base.copy(bassPercent = 0f, bassOn = true), e(-0.18f)).bassOn)
        // Measured before Bass Restoration was covered: its switch and slider as set.
        val old = e(-0.36f).copyOf(6)
        assertFalse(AutoProfile.apply(base, old).bassOn)
        assertTrue(AutoProfile.apply(base.copy(bassOn = true), old).bassOn)
        // Dragging: the song gets what was dragged to.
        for (v in listOf(5f, 20f, 50f)) assertEquals(v, AutoProfile.apply(AutoProfile.setBass(base, v, e(-0.36f)), e(-0.36f)).bassPercent, 0.01f)
        assertEquals(0f, AutoProfile.setBass(base, 0f, e(-0.36f)).bassPercent, 0f)
    }

    // Transition keeps the song's level, Bass Transition its bass body, Release follows its hits.
    @Test fun autoTransitionAndRelease() {
        val base = DspParams(enabled = true)
        // Dynamics 40 % (hi 0.8) at restore 0.5: Transition works at 0.2 dB per dB.
        fun e(level: Float, gap: Float, body: Float = -0.1f, restore: Float = 0.5f) = floatArrayOf(0.8f, 0f, 0f, -0.2f, 1f, restore, body, level, gap)
        assertEquals(1f, AutoProfile.apply(base, e(0.2f, 0f)).transitionDb, 0.01f)
        assertEquals(1.5f, AutoProfile.apply(base, e(2f, 0f)).transitionDb, 0.01f)   // 1.5 dB at most
        assertEquals(-1f, AutoProfile.apply(base, e(-2f, 0f)).transitionDb, 0.01f)   // louder: 1 dB at most
        assertEquals(0f, AutoProfile.apply(base, e(0.4f, 0f, restore = 0f)).transitionDb, 0f)
        assertEquals(0f, AutoProfile.apply(base.copy(expansionPercent = -20f), e(0.4f, 0f)).transitionDb, 0f)
        assertEquals(-0.8f, AutoProfile.apply(base, e(0f, 0f)).bassTransitionDb, 0.01f)
        assertEquals(0f, AutoProfile.apply(base, e(0f, 0f, body = 0.1f)).bassTransitionDb, 0f)
        assertEquals(0f, AutoProfile.apply(base, e(0f, 0f, restore = 0.1f)).bassTransitionDb, 0f)  // no Bass Restoration
        assertEquals(80f, AutoProfile.apply(base, e(0f, 400f)).impactReleaseMs, 0.01f)
        assertEquals(40f, AutoProfile.apply(base, e(0f, 110f)).impactReleaseMs, 0.01f)
        assertEquals(200f, AutoProfile.apply(base, e(0f, 5000f)).impactReleaseMs, 0.01f)
        assertEquals(200f, AutoProfile.apply(base, e(0f, 0f)).impactReleaseMs, 0f)   // hardly any hits: as set
        // The user's own settings shift every song.
        val mine = AutoProfile.apply(base.copy(transitionDb = -3f, bassTransitionDb = 2f, impactReleaseMs = 400f), e(0.2f, 400f))
        assertEquals(-2f, mine.transitionDb, 0.01f); assertEquals(1.2f, mine.bassTransitionDb, 0.01f); assertEquals(160f, mine.impactReleaseMs, 0.01f)
        // Measured before the level and the hits: as set.
        val old = AutoProfile.apply(base, e(2f, 400f).copyOf(7))
        assertEquals(0f, old.transitionDb, 0f); assertEquals(0f, old.bassTransitionDb, 0f); assertEquals(200f, old.impactReleaseMs, 0f)
        // Dragging: the song gets what was dragged to, within the settings' range.
        val x = e(0.2f, 400f)
        for (v in listOf(-6f, 0f, 5f)) {
            assertEquals(v, AutoProfile.apply(AutoProfile.setTransition(base, v, x), x).transitionDb, 0.01f)
            assertEquals(v, AutoProfile.apply(AutoProfile.setBassTransition(base, v, x), x).bassTransitionDb, 0.01f)
        }
        for (v in listOf(25f, 100f, 500f)) assertEquals(v, AutoProfile.apply(AutoProfile.setRelease(base, v, x), x).impactReleaseMs, 0.01f)
        for (v in listOf(-12f, 12f)) {
            val p = AutoProfile.setBassTransition(AutoProfile.setTransition(base, v, x), v, x)
            assertEquals(p, p.sanitized()); assertEquals(AutoProfile.apply(p, x), AutoProfile.apply(p, x).sanitized())
        }
        assertEquals(7f, AutoProfile.setTransition(base, 7f, null).transitionDb, 0f)
        assertEquals(300f, AutoProfile.setRelease(base, 300f, null).impactReleaseMs, 0f)
    }

    // Dragging a slider that shows the song's own value: the song gets what was dragged to.
    @Test fun autoProfileDrag() {
        val base = DspParams(enabled = true)
        val e = floatArrayOf(1.6f, 0.8f, 0.5f, -1.0f, 1f, 1f)  // Dynamics x 0.5, Impact x 0.25, Presence - 30, Air + 8
        for (v in listOf(10f, 15f, 25f)) assertEquals(v, AutoProfile.apply(AutoProfile.setDynamics(base, v, e), e).expansionPercent, 0.01f)
        for (v in listOf(10f, 11f)) assertEquals(v, AutoProfile.apply(AutoProfile.setImpact(base, v, e), e).impactPercent, 0.01f)
        for (v in listOf(0f, 40f, 70f)) assertEquals(v, AutoProfile.apply(AutoProfile.setPresence(base, v, e), e).presencePercent, 0.01f)
        for (v in listOf(8f, 15f)) assertEquals(v, AutoProfile.apply(AutoProfile.setAir(base, v, e), e).airPercent, 0.01f)
        // The setting every song starts from moves to match.
        assertEquals(30f, AutoProfile.setDynamics(base, 15f, e).expansionPercent, 0.01f)
        assertEquals(70f, AutoProfile.setPresence(base, 40f, e).presencePercent, 0.01f)
        // Past the song's limit: nothing more changes (Dynamics 20 at most here, already there from 50).
        val capped = floatArrayOf(0.8f, 0f, 0f, -0.2f, 0.1f, 0.9f)
        assertEquals(base, AutoProfile.setDynamics(base, 35f, capped))
        assertEquals(15f, AutoProfile.setDynamics(base, 15f, capped).expansionPercent, 0.01f)
        // Off and compression are as set; so is everything without a song's effects.
        assertEquals(0f, AutoProfile.setImpact(base, 0f, e).impactPercent, 0f)
        assertEquals(-20f, AutoProfile.setDynamics(base, -20f, e).expansionPercent, 0f)
        assertEquals(33f, AutoProfile.setDynamics(base, 33f, null).expansionPercent, 0f)
        assertEquals(60f, AutoProfile.setAir(base, 60f, null).airPercent, 0f)
        // Saved in range, whatever the song.
        for (hi in listOf(-1f, 0.5f, 3f)) for (v in 0..100 step 5) {
            val x = floatArrayOf(hi, 1f, hi - 1f, hi, 0f, 1f)
            val p = AutoProfile.setAir(AutoProfile.setPresence(AutoProfile.setImpact(AutoProfile.setDynamics(base, v / 2f, x), v.toFloat(), x), v.toFloat(), x), v.toFloat(), x)
            assertEquals(p, p.sanitized())
        }
    }

    // What the scanners run for a song: pass 1 once, the effects once (at the reference settings, on a
    // 40 s section from 25 %), and the limiter level only for the playing / next song.
    @Test fun analyseSongPasses() {
        val base = DspParams(enabled = true, limiterOn = true)
        val calls = mutableListOf<String>()
        val measure = { _: Float -> calls += "measure"; floatArrayOf(200f, 0f, 1f, 13f, -20f, 4f, 1f, 1f, 24f, 0f, 24f, 96000f, -1f, -12f) }
        val play = { v: FloatArray, _: IntArray, _: Float, _: FloatArray?, from: Float, seconds: Float, effects: Boolean ->
            calls += "play ${v[1].toInt()} from ${from.toInt()} for ${seconds.toInt()}" + if (effects) " +effects" else ""
            // limiter level; cymbals +1.6; the level at the song's own Dynamics (25 %) is what counts
            floatArrayOf(-0.3f * (v[1] / 50f), 1.6f, 0f, 0f, -0.2f, 1f, 1f, -0.36f, if (v[1] == 25f) 0.5f else 9f, 400f)
        }
        // The library: no limiter level.
        val lib = analyseSong(null, 10, 20, 1f, base, false, measure, play)!!
        assertEquals(listOf("measure", "play 50 from 50 for 40 +effects", "play 25 from 50 for 40"), calls)
        assertEquals(0.5f, lib.effects!![SongAnalysis.E_LEVEL], 0f); assertEquals(400f, lib.effects!![SongAnalysis.E_HIT_GAP], 0f)
        assertEquals(SongAnalysis.EFFECTS_VERSION, lib.effectsKey)
        assertFalse(lib.hasHold)
        // Held down by the limiter: it isn't turned up for that; only by itself is.
        fun levelWith(hold: Float) = analyseSong(null, 10, 20, 1f, base, false, measure, { _, _, _, _, _, _, _ -> floatArrayOf(hold, 0.8f, 0f, 0f, 0f, 1f, 1f, 0f, -0.4f, 0f) })!!.effects!![SongAnalysis.E_LEVEL]
        assertEquals(0f, levelWith(-2f), 0f); assertEquals(-0.4f, levelWith(0f), 0f)
        // Changed sliders / EQ / Volume don't make it out of date.
        calls.clear()
        assertEquals(null, analyseSong(lib, 10, 20, 1f, base.copy(impactPercent = 45f, eqOn = true, volumeDb = -6f), false, measure, play))
        assertEquals(emptyList<String>(), calls)
        // Next to play: the limiter level over the whole song, as it will play (auto: Dynamics 25 %).
        val next = analyseSong(lib, 10, 20, 1f, base, true, measure, play)!!
        assertEquals(listOf("play 25 from 0 for 0"), calls)
        assertEquals(-0.15f, next.holdFor(AutoProfile.apply(base, next).toNativeValues(), base.toNativeOrder(), 1f)!!, 0.001f)
        calls.clear()
        assertEquals(null, analyseSong(next, 10, 20, 1f, base, true, measure, play))  // up to date
        assertEquals(emptyList<String>(), calls)
        assertTrue(analyseSong(next, 10, 21, 1f, base, false, measure, play) != null)  // the file changed
        // A short song: the whole of it. Auto off: no effects.
        calls.clear()
        analyseSong(null, 10, 20, 1f, base, false, { _: Float -> floatArrayOf(45f, 0f, 1f, 13f, -20f, 4f, 1f, 1f, 24f, 0f, 24f, 96000f, -1f, -12f) }, play)
        assertEquals(listOf("play 50 from 0 for 0 +effects", "play 25 from 0 for 0"), calls)
        calls.clear()
        val manual = analyseSong(null, 10, 20, 1f, base.copy(autoPerSong = false), false, measure, play)!!
        assertEquals(listOf("measure"), calls)
        assertEquals(null, manual.effects)
        assertEquals(null, analyseSong(null, 10, 20, 1f, base, false, { null }, play))  // cancelled
        // Effects from before Bass Restoration: used as they are (also from the saved line), and measured again.
        val before = lib.copy(effectsKey = 3, effects = lib.effects!!.copyOf(6))
        assertEquals(before, SongAnalysis.fromLine(before.toLine("k"))!!.second)
        assertEquals(6, before.currentEffects!!.size)
        calls.clear()
        assertEquals(lib, analyseSong(before, 10, 20, 1f, base, false, measure, play))
        assertEquals(listOf("play 50 from 50 for 40 +effects", "play 25 from 50 for 40"), calls)
        // So are those from before the level and the hits.
        val four = lib.copy(effectsKey = 4, effects = lib.effects!!.copyOf(7))
        assertEquals(four, SongAnalysis.fromLine(four.toLine("k"))!!.second)
        assertEquals(7, four.currentEffects!!.size); assertTrue(four.needsEffects)
        assertEquals(lib, SongAnalysis.fromLine(lib.toLine("k"))!!.second)
    }

    // Which songs the library's analysis still has work for, without opening the files.
    @Test fun workLeft() {
        val p = DspParams(enabled = true)
        val measured = SongAnalysis(1, 1, 60f, 0f, null, 1f, rate = 44100, loudnessLufs = -14f)
        val full = measured.copy(effectsKey = SongAnalysis.EFFECTS_VERSION, effects = FloatArray(SongAnalysis.EFFECTS_SIZE))
        assertTrue(SongAnalysis.workLeft(null, p))
        assertTrue(SongAnalysis.workLeft(measured, p))
        assertFalse(SongAnalysis.workLeft(full, p))
        assertTrue(SongAnalysis.workLeft(full.copy(loudnessLufs = SongAnalysis.NOT_MEASURED), p))
        assertTrue(SongAnalysis.workLeft(full.copy(effectsKey = 4, effects = FloatArray(7)), p))  // an older way
        assertFalse(SongAnalysis.workLeft(measured, p.copy(autoPerSong = false)))
        assertFalse(SongAnalysis.workLeft(measured, DspParams(enabled = false)))
    }

    // ReplayGain from the measured loudness (files without tags): -18 LUFS reference, album = power mean.
    @Test fun measuredGain() {
        fun an(lufs: Float, seconds: Float = 200f) = SongAnalysis(1, 1, seconds, 0f, null, 1f, rate = 44100, loudnessLufs = lufs)
        assertEquals(-6f, MeasuredGain.trackDb(an(-12f))!!, 0.001f)
        assertEquals(null, MeasuredGain.trackDb(an(SongAnalysis.NOT_MEASURED)))   // not measured yet
        assertEquals(null, MeasuredGain.trackDb(an(-200f)))                       // silent
        // Two equally long songs at -10 and -20 LUFS: 10*log10((10^-1 + 10^-2) / 2) = -12.6 LUFS.
        assertEquals(-18f + 12.596f, MeasuredGain.albumDb(listOf(an(-10f), an(-20f)))!!, 0.01f)
        assertEquals(null, MeasuredGain.albumDb(listOf(an(-10f), null)))          // until the whole album is measured
        MeasuredGain.setLibrary(listOf(listOf("a", "b"), listOf("c")))
        val others = mapOf("b" to an(-20f))
        assertEquals(-18f + 12.596f, MeasuredGain.db("a", an(-10f), album = true) { others[it] }!!, 0.01f)
        assertEquals(-8f, MeasuredGain.db("a", an(-10f), album = false) { others[it] }!!, 0.001f)
        assertEquals(-8f, MeasuredGain.db("a", an(-10f), album = true) { null }!!, 0.001f)  // b not analysed: track gain
        assertEquals(0.5012f, MeasuredGain.linear(-6f), 0.001f)
        assertEquals(1f, MeasuredGain.linear(+3f), 0.001f)  // never boosts
        MeasuredGain.setLibrary(emptyList())
        // Saved and read back; a line from before the loudness reads as not measured.
        val a = an(-9.2f)
        assertEquals(a, SongAnalysis.fromLine(a.toLine("k"))!!.second)
        val old = a.toLine("k").split('\t').take(16).joinToString("\t")
        assertFalse(SongAnalysis.fromLine(old)!!.second.hasLoudness)
    }

    // A song without tags: pass 1 learns its loudness, then measures again at the gain it will play with.
    @Test fun analyseSongWithMeasuredGain() {
        val base = DspParams(enabled = true, limiterOn = true, autoPerSong = false, preGainDb = 0f)
        val gains = mutableListOf<Float>()
        val measure = { db: Float -> gains += db; floatArrayOf(200f, 0f, 1f, 13f, -20f, 4f, 1f, 1f, 24f, 0f, 24f, 96000f, -1f, -12f) }
        val play = { _: FloatArray, _: IntArray, g: Float, _: FloatArray?, _: Float, _: Float, _: Boolean -> floatArrayOf(-0.5f + 0f * g) }
        val measured = { x: SongAnalysis -> MeasuredGain.linear(MeasuredGain.trackDb(x)) }
        val a = analyseSong(null, 10, 20, 1f, base, true, measure, play, measured)!!
        assertEquals(listOf(0f, -6f), gains.map { Math.round(it).toFloat() })  // at 0 dB, then at -6 dB
        assertEquals(0.501f, a.inputGain, 0.001f)
        // Next time it starts at the measured gain: nothing to measure again.
        gains.clear()
        assertEquals(null, analyseSong(a, 10, 20, 1f, base, true, measure, play, measured))
        assertEquals(emptyList<Float>(), gains)
        // An analysis from before the loudness: pass 1 once more, keeping what still holds.
        gains.clear()
        val old = a.copy(loudnessLufs = SongAnalysis.NOT_MEASURED, inputGain = 1f)
        val again = analyseSong(old, 10, 20, 1f, base, false, measure, play, measured)!!
        assertTrue(again.hasLoudness)
        assertEquals(0.501f, again.inputGain, 0.001f)
    }

    // The Now playing "Quality" line, from pass 1's true resolution.
    @Test fun resolution() {
        fun r(bitsUsed: Int, cliff: Float, fileBits: Int, rate: Int) =
            resolutionLabel(SongAnalysis(1, 1, 60f, 0f, null, 1f, bitsUsed = bitsUsed, cliffHz = cliff, fileBits = fileBits, rate = rate))
        assertEquals("True 24-bit / 96 kHz", r(24, 0f, 24, 96000))
        assertEquals("True 16-bit / 44.1 kHz", r(16, 21800f, 16, 44100))  // a CD's own filter near 22 kHz
        assertEquals("Upsampled from 44.1 / 48 kHz: nothing above 21.8 kHz (24-bit)", r(24, 21750f, 24, 96000))
        assertEquals("Upsampled CD audio: 16-bit, nothing above 22.0 kHz", r(16, 22000f, 24, 192000))
        assertEquals("16-bit audio padded to 24 bits (88.2 kHz)", r(16, 0f, 24, 88200))
        assertEquals("Likely from a lossy file (MP3 / AAC): treble stops at 18.9 kHz", r(16, 18859f, 16, 44100))
        assertEquals("True 24-bit / 48 kHz", r(32, 0f, 24, 48000))  // (a float decode of a 24-bit file)
        assertEquals(null, r(32, 16000f, 0, 44100))   // a lossy codec: its Source line says so
        assertEquals(null, r(0, 0f, -1, 176400))      // DSD
        assertEquals(null, r(0, 0f, 0, 0))            // not measured yet
        // Saved and read back; an older line (11 fields) reads as not measured.
        val a = SongAnalysis(5, 6, 60f, 0f, null, 1f, bitsUsed = 16, cliffHz = 22000f, fileBits = 24, rate = 96000, peakDb = -0.3f)
        assertEquals(a, SongAnalysis.fromLine(a.toLine("k"))!!.second)
        val old = a.toLine("k").split('\t').take(11).joinToString("\t")
        assertFalse(SongAnalysis.fromLine(old)!!.second.hasResolution)
    }

    // DSD as PCM: +6 dB, less where the song's peaks would clip; nothing until analysed or for PCM.
    @Test fun dsdGain() {
        fun dsd(peak: Float) = SongAnalysis(1, 1, 60f, 0f, null, 1f, bitsUsed = 32, fileBits = -1, rate = 176400, peakDb = peak)
        assertEquals(6f, dsdGainDb(true, dsd(-9f)), 0.001f)
        assertEquals(3.5f, dsdGainDb(true, dsd(-4.5f)), 0.001f)   // peaks at -4.5: +3.5 leaves 1 dB
        assertEquals(0f, dsdGainDb(true, dsd(0.5f)), 0.001f)      // already over full scale: nothing
        assertEquals(0f, dsdGainDb(false, dsd(-9f)), 0.001f)      // switched off
        assertEquals(0f, dsdGainDb(true, null), 0.001f)           // not analysed yet
        assertEquals(0f, dsdGainDb(true, dsd(-9f).copy(fileBits = 24)), 0.001f)  // not DSD
    }

    @Test fun restoreLabel() {
        assertEquals("Restoring fully: this song has lost dynamics", restoreLabel(0.99f))
        assertEquals("Restoring 4 %: this song is already dynamic, so it gets less", restoreLabel(0.04f))
    }

    // These labels once used a format string containing "% (", which crashed the DSP screen.
    @Test fun labelsFormat() {
        assertEquals("50 % (ratio 1:1.25 below 150 Hz)", DspParams(bassPercent = 50f).bassLabel)
        assertEquals("100 % (ratio 1:1.50 below 150 Hz)", DspParams(bassPercent = 100f).bassLabel)
        assertEquals("50 % (up to +6 dB)", DspParams(impactPercent = 50f).impactLabel)
        assertEquals("0 % (up to +0 dB)", DspParams(impactPercent = 0f).impactLabel)
    }
}
