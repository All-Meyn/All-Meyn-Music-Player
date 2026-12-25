package com.allmeyn.player.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class LyricsTest {
    private fun source(b: ByteArray) = object : ByteSource {
        override val size = b.size.toLong()
        override fun read(pos: Long, count: Int): ByteArray =
            if (pos >= b.size) ByteArray(0) else b.copyOfRange(pos.toInt(), minOf(b.size.toLong(), pos + count).toInt())
    }

    private fun bytes(vararg parts: Any): ByteArray {
        val o = ByteArrayOutputStream()
        for (p in parts) when (p) {
            is String -> o.write(p.toByteArray(Charsets.ISO_8859_1))
            is ByteArray -> o.write(p)
            is Int -> o.write(p)
        }
        return o.toByteArray()
    }
    private fun be(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun le(v: Int) = be(v).reversedArray()
    private fun safe(v: Int) = byteArrayOf((v shr 21 and 0x7F).toByte(), (v shr 14 and 0x7F).toByte(), (v shr 7 and 0x7F).toByte(), (v and 0x7F).toByte())

    @Test fun parsesLrc() {
        val l = Lyrics.parse("[ar:Somebody]\r\n[00:10.50]First\r\n[00:05]Before\n[01:02.5][00:20.123] Twice \n[00:12.00]<00:12.00> Word <00:12.50> by word\n[00:15.00]\n")!!
        assertTrue(l.synced)
        assertEquals(listOf(5_000L, 10_500L, 12_000L, 15_000L, 20_123L, 62_500L), l.lines.map { it.ms })
        assertEquals(listOf("Before", "First", "Word by word", "", "Twice", "Twice"), l.lines.map { it.text })
        assertEquals(-1, l.lineAt(4_999)); assertEquals(0, l.lineAt(5_000)); assertEquals(1, l.lineAt(11_999)); assertEquals(5, l.lineAt(999_999))
        // [offset] in ms: positive = sooner.
        assertEquals(9_500L, Lyrics.parse("[offset:+500]\n[00:10.00]x")!!.lines[0].ms)
    }

    @Test fun parsesPlainText() {
        val l = Lyrics.parse("\n[ti:Song]\nOne\n\nTwo\n\n")!!
        assertFalse(l.synced)
        assertEquals(listOf("One", "", "Two"), l.lines.map { it.text })
        assertEquals(-1, l.lineAt(5_000))
        assertNull(Lyrics.parse(" \n\n")); assertNull(Lyrics.parse("[ar:x]")); assertNull(Lyrics.parse("[00:01.00]\n[00:02.00]"))
    }

    private fun id3(version: Int, vararg frames: Pair<String, ByteArray>): ByteArray {
        val body = bytes(*frames.map { (id, d) -> bytes(id, if (version == 4) safe(d.size) else be(d.size), 0, 0, d) }.toTypedArray(), ByteArray(20))
        return bytes("ID3", version, 0, 0, safe(body.size), body)
    }

    @Test fun readsId3() {
        val uslt = bytes(1, "eng", 0xFF, 0xFE, 0, 0, "Hej d\u00e5\nTv\u00e5".toByteArray(Charsets.UTF_16LE).let { bytes(0xFF, 0xFE, it) })
        for (v in 3..4) {
            val l = LyricsTags.read(source(bytes(id3(v, "TIT2" to bytes(0, "Title"), "USLT" to uslt), ByteArray(200))))!!
            assertEquals(listOf("Hej d\u00e5", "Tv\u00e5"), l.lines.map { it.text })
            assertFalse(l.synced)
        }
        // SYLT is timed, so it wins; one part per line, then word by word.
        val lines = bytes(3, "eng", 2, 1, 0, "One", 0, be(1000), "Two", 0, be(2500))
        val l = LyricsTags.read(source(bytes(id3(3, "USLT" to uslt, "SYLT" to lines), ByteArray(50))))!!
        assertTrue(l.synced)
        assertEquals(listOf(Lyrics.Line(1000, "One"), Lyrics.Line(2500, "Two")), l.lines)
        val words = bytes(3, "eng", 2, 1, 0, "Hel", 0, be(1000), "lo", 0, be(1200), "\nyou", 0, be(3000))
        assertEquals(listOf(Lyrics.Line(1000, "Hello"), Lyrics.Line(3000, "you")), LyricsTags.read(source(id3(4, "SYLT" to words)))!!.lines)
        // DSF: the tag at the header's pointer.
        val tag = id3(3, "USLT" to uslt)
        assertEquals(2, LyricsTags.read(source(bytes("DSD ", le(28), le(0), le(0), le(0), le(100), le(0), ByteArray(72), tag)))!!.lines.size)
    }

    private fun comments(vararg c: String): ByteArray =
        bytes(le(3), "ref", le(c.size), *c.map { it.toByteArray() }.map { bytes(le(it.size), it) }.toTypedArray())

    @Test fun readsVorbisComments() {
        val c = comments("TITLE=x", "UNSYNCEDLYRICS=plain", "lyrics=[00:01.00]caf\u00e9")
        val flac = bytes("fLaC", 0, 0, 0, 34, ByteArray(34), 0x84, 0, c.size shr 8, c.size and 0xFF, c, ByteArray(40))
        assertEquals(listOf(Lyrics.Line(1000, "caf\u00e9")), LyricsTags.read(source(flac))!!.lines)
        // Ogg: the comments run over two pages.
        val packet = bytes("OpusTags", comments("LYRICS=" + "la ".repeat(200)))
        fun page(segs: List<Int>, data: ByteArray) = bytes("OggS", 0, 0, ByteArray(8), le(7), le(0), le(0), segs.size, *segs.toTypedArray<Any>(), data)
        val rest = packet.size - 510
        val ogg = bytes(page(listOf(19), ByteArray(19)), page(listOf(255, 255), packet.copyOf(510)), page(listOf(rest), packet.copyOfRange(510, packet.size)))
        assertTrue(rest in 1..254)
        assertEquals(1, LyricsTags.read(source(ogg))!!.lines.size)
    }

    @Test fun readsMp4() {
        fun atom(name: String, d: ByteArray) = bytes(be(d.size + 8), name, d)
        val lyr = atom("\u00a9lyr", atom("data", bytes(be(1), be(0), "One\nTwo")))
        val meta = atom("meta", bytes(be(0), atom("hdlr", ByteArray(25)), atom("ilst", bytes(atom("\u00a9nam", ByteArray(4)), lyr))))
        val file = bytes(atom("ftyp", ByteArray(12)), atom("mdat", ByteArray(50)), atom("moov", bytes(atom("mvhd", ByteArray(10)), atom("udta", meta))))
        assertEquals(listOf("One", "Two"), LyricsTags.read(source(file))!!.lines.map { it.text })
    }

    @Test fun damagedFilesGiveNothing() {
        assertNull(LyricsTags.read(source(ByteArray(0))))
        assertNull(LyricsTags.read(source(bytes("fLaC", 0x84, 0, 0, 200, le(9999), ByteArray(60)))))
        val good = id3(4, "USLT" to bytes(3, "eng", 0, "text"))
        for (n in good.indices) LyricsTags.read(source(good.copyOf(n)))  // (cut anywhere: no exception)
        for (seed in 1..300) {
            val r = java.util.Random(seed.toLong())
            val b = ByteArray(300).also(r::nextBytes)
            listOf("ID3\u0003", "fLaC", "OggS", "DSD ", "FRM8")[seed % 5].toByteArray(Charsets.ISO_8859_1).copyInto(b)
            LyricsTags.read(source(b))
        }
    }
}
