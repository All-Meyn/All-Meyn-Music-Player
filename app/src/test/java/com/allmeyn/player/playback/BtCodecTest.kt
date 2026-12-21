package com.allmeyn.player.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class BtCodecTest {
    @Test fun labels() {
        // Sample rate / bits flags as BluetoothCodecConfig's.
        assertEquals("LDAC 990 kbps · 96 kHz / 24-bit", BtCodec(BtCodec.LDAC, 0x08, 0x2, 1000).label)
        assertEquals("LDAC 909 kbps · 44.1 kHz / 24-bit", BtCodec(BtCodec.LDAC, 0x01, 0x2, 1000).label)
        assertEquals("LDAC 660 kbps · 48 kHz / 16-bit", BtCodec(BtCodec.LDAC, 0x02, 0x1, 1001).label)
        assertEquals("LDAC adaptive (up to 990 kbps) · 96 kHz / 32-bit", BtCodec(BtCodec.LDAC, 0x08, 0x4, 1003).label)
        assertEquals("aptX 352 kbps · 44.1 kHz / 16-bit", BtCodec(BtCodec.APTX, 0x01, 0x1, 0).label)
        assertEquals("aptX HD 576 kbps · 48 kHz / 24-bit", BtCodec(BtCodec.APTX_HD, 0x02, 0x2, 0).label)
        assertEquals("AAC ≤ 320 kbps · 44.1 kHz / 16-bit", BtCodec(BtCodec.AAC, 0x01, 0x1, 0).label)
        assertEquals("SBC ~328 kbps · 44.1 kHz / 16-bit", BtCodec(BtCodec.SBC, 0x01, 0x1, 0).label)
        assertEquals("Codec 42 · 48 kHz", BtCodec(42, 0x02, 0, 0).label)
        assertEquals("SBC ~328 kbps", BtCodec(BtCodec.SBC, 0, 0, 0).label)
    }
}
