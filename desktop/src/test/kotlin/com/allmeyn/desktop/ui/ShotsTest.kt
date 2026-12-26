package com.allmeyn.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import com.allmeyn.desktop.library.*
import com.allmeyn.player.library.Track
import com.allmeyn.player.ui.glass.GlassOverlayHost
import org.jetbrains.skia.*
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.File
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test

@OptIn(ExperimentalComposeUiApi::class)
class ShotsTest {
    @Test fun shots() {
        System.setProperty("allmeyn.engineDir", "none")
        val dir = File.createTempFile("allmeyn", "").apply { delete(); mkdirs() }
        val tracks = (0 until 24).map { i ->
            val b = BufferedImage(500, 500, BufferedImage.TYPE_INT_RGB); val g = b.createGraphics()
            g.paint = GradientPaint(0f, 0f, Color.getHSBColor(i * 0.13f, .8f, .9f), 500f, 500f, Color.getHSBColor(i * 0.13f + .2f, .9f, .35f)); g.fillRect(0, 0, 500, 500)
            g.color = Color.WHITE; g.fillOval(100 + i * 53 % 200, 180, 140, 140)
            val f = File(dir, "c$i.png"); ImageIO.write(b, "png", f)
            Track("C:\\M\\$i.flac", "C:\\M", "M", "$i.flac", "Song number ${i + 1}", "Artist $i", "Album ${'A' + i}", "Artist $i", 1, 1, 2000 + i, 200000, "FLAC", 96000, 24, f.path, 0, 1)
        }
        LibraryCache.write(File(dir, "library.tsv"), tracks)
        QueueStore.write(File(dir, "queue.tsv"), QueueSnapshot(tracks.map { it.uri }, null, 3, 60000, false, "OFF"))
        for (dark in listOf(true, false)) {
            val library = DesktopLibrary(dir)
            val scene = ImageComposeScene(1240, 800) {
                AllMeynTheme(dark) { GlassOverlayHost { CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        val scope = rememberCoroutineScope(); val player = remember { PlayerController(scope) }
                        App(library, player, { null }, remember { ShortcutTarget() })
                    }
                } } }
            }
            var t = 0L
            fun frames(n: Int = 30) { repeat(n) { t += 16_000_000; scene.render(t).close(); Thread.sleep(10) } }
            fun ev(e: PointerEventType, x: Float, y: Float) { scene.sendPointerEvent(e, Offset(x, y)) }
            fun click(x: Float, y: Float) { ev(PointerEventType.Move, x, y); ev(PointerEventType.Press, x, y); frames(4); ev(PointerEventType.Release, x, y); frames(40) }
            fun shot(n: String) {
                val a = System.nanoTime(); frames(10); println("SHOTS $n ${(System.nanoTime() - a) / 10_000_000 - 10} ms/frame")
                val s = Base64.getEncoder().encodeToString(scene.render(t).encodeToData(EncodedImageFormat.JPEG, 80)!!.bytes)
                s.chunked(1000).forEach { println("IMG w${if (dark) "d" else "l"}-$n $it") }
            }
            fun nav(i: Int) = click(80f, 145f + 44f * i)
            frames(60); Thread.sleep(1500); frames(60); shot("1albums")
            nav(8); shot("2re"); ev(PointerEventType.Scroll, 700f, 400f); 
            nav(6); shot("3playlists"); click(1160f, 48f); shot("4new")
            click(300f, 300f); nav(4); shot("5songs"); nav(11); shot("6settings")
            nav(7); shot("7queue"); nav(9); shot("8eq")
            scene.close()
        }
    }
}
