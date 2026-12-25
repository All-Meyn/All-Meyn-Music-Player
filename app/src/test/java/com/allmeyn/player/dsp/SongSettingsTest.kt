package com.allmeyn.player.dsp

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SongSettingsTest {
    @get:Rule val dir = TemporaryFolder()
    private val file get() = File(dir.root, "s.tsv")
    private val base = DspParams(enabled = true, volumeDb = -3f, crossfeed = 2)

    @Before fun open() {
        SongSettings.init(file)
        SongSettings.albums = mapOf("a1" to "x\u0001a", "a2" to "x\u0001a", "b1" to "x\u0001b")
    }
    @After fun close() { SongSettings.init(File(dir.root, "none")); SongSettings.albums = emptyMap() }

    @Test fun songOverAlbumOverUsual() {
        assertEquals(base, SongSettings.resolve(base, "a1"))
        SongSettings.save("a1", SongSettings.Scope.ALBUM, base.copy(impactPercent = 11f, volumeDb = 5f))
        val album = SongSettings.resolve(base, "a2")
        assertEquals(11f, album.impactPercent, 0f)
        assertFalse(album.autoPerSong); assertTrue(album.ownSettings)
        assertEquals(-3f, album.volumeDb, 0f); assertEquals(2, album.crossfeed)  // not the engine's stages: the usual
        SongSettings.save("a1", SongSettings.Scope.SONG, base.copy(impactPercent = 22f))
        assertEquals(22f, SongSettings.resolve(base, "a1").impactPercent, 0f)
        assertEquals(11f, SongSettings.resolve(base, "a2").impactPercent, 0f)
        assertEquals(base, SongSettings.resolve(base, "b1"))
        assertEquals(base, SongSettings.resolve(base, null))
        // The engine's switch still rules.
        assertFalse(SongSettings.resolve(base.copy(enabled = false, crossfeed = 0), "a1").processes)
        // Removed: first the song's, then the album's.
        SongSettings.remove("a1"); assertEquals(SongSettings.Scope.ALBUM, SongSettings.scopeOf("a1"))
        SongSettings.remove("a1"); assertNull(SongSettings.scopeOf("a2"))
        // A song whose album isn't known can't be saved as an album.
        SongSettings.save("unknown", SongSettings.Scope.ALBUM, base)
        assertNull(SongSettings.scopeOf("unknown"))
    }

    @Test fun editing() {
        // No settings of its own: the change is for everything.
        assertEquals(base.copy(airPercent = 9f), SongSettings.edit(base, base.copy(airPercent = 9f), "a1"))
        SongSettings.save("a1", SongSettings.Scope.SONG, base)
        val shown = SongSettings.resolve(base, "a1")
        // An engine stage: saved for the song, the usual settings stay.
        assertEquals(base, SongSettings.edit(base, shown.copy(airPercent = 30f, deepBassOn = true), "a1"))
        assertEquals(30f, SongSettings.resolve(base, "a1").airPercent, 0f)
        assertTrue(SongSettings.resolve(base, "a1").deepBassOn)
        // Volume and the switch: for everything.
        val g = SongSettings.edit(base, shown.copy(volumeDb = -6f, enabled = false), "a1")
        assertEquals(base.copy(volumeDb = -6f, enabled = false), g)
    }

    @Test fun gentleAsHeard() {
        SongSettings.save("a1", SongSettings.Scope.SONG, base.copy(gentleRating = true))
        assertEquals(1f, SongSettings.resolve(base, "a1").toNativeValues().let { it[it.size - 9] }, 0f)
        SongSettings.save("b1", SongSettings.Scope.SONG, base.copy(gentleRating = true, autoPerSong = false))  // (didn't count)
        assertEquals(0f, SongSettings.resolve(base, "b1").toNativeValues().let { it[it.size - 9] }, 0f)
    }

    @Test fun savedAndReadBack() {
        val p = DspParams(enabled = true, preGainDb = -5f, declipOn = true, companderOn = false, expansionPercent = -12.5f, bassOn = true, deepBassOn = true, deepBassPercent = 61f, harshOn = true, harshPercent = 64f)
        SongSettings.save("a1", SongSettings.Scope.SONG, p)
        SongSettings.save("a1", SongSettings.Scope.ALBUM, base)
        val before = SongSettings.state.value
        SongSettings.flush()
        SongSettings.init(file)
        assertEquals(before, SongSettings.state.value)
        assertEquals(p.withEngine(p), SongSettings.resolve(p, "a1").copy(autoPerSong = true, ownSettings = false))
        // Damaged or older lines: what's there, in range; the rest are the defaults.
        assertNull(SongSettings.fromLine("nothing"))
        val (_, odd) = SongSettings.fromLine("s:x\timpactPercent=900;airPercent=NaN;new=1")!!
        assertEquals(100f, odd.impactPercent, 0f); assertEquals(DspParams().airPercent, odd.airPercent, 0f)
        file.writeText("something else"); SongSettings.init(file)
        assertTrue(SongSettings.state.value.isEmpty())
    }
}
