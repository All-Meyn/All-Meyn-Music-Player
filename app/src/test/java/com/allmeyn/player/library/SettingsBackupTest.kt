package com.allmeyn.player.library

import com.allmeyn.player.dsp.ConvKind
import com.allmeyn.player.dsp.ConvolutionFilter
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.EqBand
import com.allmeyn.player.dsp.EqFilterType
import com.allmeyn.player.dsp.EqProfile
import com.allmeyn.player.dsp.GraphicPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsBackupTest {
    private fun track(uri: String, title: String, artist: String, album: String) =
        Track(uri, "", "", "", title, artist, album, "", 0, 0, 0, 0, "", 0, 0, "", 0, 0)

    @Test fun roundTrip() {
        val eq = EqProfile("HD 650", -6f, listOf(EqBand(EqFilterType.LOW_SHELF, 105f, 5.5f, 0.71f), EqBand(EqFilterType.PEAK, 3000f, -2f, 2f)))
        val dsp = DspParams(
            enabled = true, expansionPercent = 30f, impactPercent = 20f, gentleRating = true, crossfeed = 2, deepBassOn = true, deepBassPercent = 65f, harshOn = true, harshPercent = 40f, lowVolumeOn = true, lowVolumePercent = 60f, volumeDb = -3f,
            eqOn = true, eq = eq, convOn = true, convGainDb = -2f,
            conv = ConvolutionFilter(ConvKind.GRAPHIC, "Mine", graphic = listOf(GraphicPoint(20f, 1f), GraphicPoint(20000f, -2f))),
        )
        val text = SettingsBackup.encode(dsp, listOf(eq), "# outputs\nenabled=true\n[usb:KA17]\nlabel=KA17\n", listOf("Rock" to listOf(SettingsBackup.SongRef("Urgent", "Foreigner", "4"))))
        val c = SettingsBackup.decode(text)!!
        assertEquals(dsp.sanitized(), c.dsp)
        assertEquals(listOf(eq), c.eqProfiles)
        assertEquals("# outputs\nenabled=true\n[usb:KA17]\nlabel=KA17\n", c.outputEqs)
        assertEquals(listOf("Rock" to listOf(SettingsBackup.SongRef("Urgent", "Foreigner", "4"))), c.playlists)
        assertNull(SettingsBackup.decode("hello"))
    }

    // An impulse response is a WAV of its own: the filter (and its switch) stay behind.
    @Test fun impulseResponseStaysBehind() {
        val dsp = DspParams(convOn = true, conv = ConvolutionFilter(ConvKind.IMPULSE, "Room", irFile = "/data/x.wav"))
        val c = SettingsBackup.decode(SettingsBackup.encode(dsp, emptyList(), "", emptyList()))!!
        assertEquals(false, c.dsp!!.convOn)
        assertEquals(ConvKind.NONE, c.dsp!!.conv.kind)
    }

    // Playlists: songs found by title / artist / album (case and spacing ignored), else title / artist.
    @Test fun matchByTags() {
        val lib = listOf(
            track("C:/Music/a.flac", "Urgent", "Foreigner", "4"),
            track("C:/Music/b.flac", "Money For Nothing", "Dire Straits", "Brothers in Arms"),
            track("C:/Music/c.flac", "Money For Nothing", "Dire Straits", "Sultans (Best of)"),
        )
        val refs = listOf(
            SettingsBackup.SongRef("urgent", "FOREIGNER", " 4 "),
            SettingsBackup.SongRef("Money For Nothing", "Dire Straits", "Sultans (Best of)"),
            SettingsBackup.SongRef("Money  for nothing", "Dire Straits", "Live"),  // other album: first by title / artist
            SettingsBackup.SongRef("Not here", "Nobody", ""),
        )
        assertEquals(listOf("C:/Music/a.flac", "C:/Music/c.flac", "C:/Music/b.flac"), SettingsBackup.match(refs, lib).map { it.uri })
        val phone = listOf(track("content://x/1", "Urgent", "Foreigner", "4"))
        assertEquals(listOf(SettingsBackup.SongRef("Urgent", "Foreigner", "4")), SettingsBackup.refs(listOf("content://x/1", "gone"), phone))
    }
}
