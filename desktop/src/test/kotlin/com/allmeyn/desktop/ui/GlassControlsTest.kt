package com.allmeyn.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import com.allmeyn.player.ui.glass.AlertDialog
import com.allmeyn.player.ui.glass.Button
import com.allmeyn.player.ui.glass.DropdownMenu
import com.allmeyn.player.ui.glass.DropdownMenuItem
import com.allmeyn.player.ui.glass.FilterChip
import com.allmeyn.player.ui.glass.GlassOverlayHost
import com.allmeyn.player.ui.glass.LocalPrismalLayers
import com.allmeyn.player.ui.glass.OutlinedButton
import com.allmeyn.player.ui.glass.Slider
import com.allmeyn.player.ui.glass.Switch
import com.allmeyn.player.ui.glass.closeTopOverlay
import com.allmeyn.player.ui.glass.prismalPanel
import com.allmeyn.player.ui.glass.rememberPrismalLayers
import com.styropyr0.prismal.sources.prismalGlassLayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Draws the glass (shared with Android) as the app does and works it with the mouse: a shader that Skia
 * won't compile, or a control calling something this Material 3 doesn't have, builds but crashes when drawn.
 */
@OptIn(ExperimentalComposeUiApi::class)
class GlassControlsTest {
    @Test fun buttonsAndChips() {
        var clicks = ""
        scene({
            Column {
                Button(onClick = { clicks += "a" }) { Text("One") }
                OutlinedButton(onClick = { clicks += "b" }) { Text("Two") }
                FilterChip(selected = true, onClick = { clicks += "c" }, label = { Text("On") })
                Button(onClick = { clicks += "d" }, enabled = false) { Text("Off") }
            }
        }) { click(30f, 22f); click(30f, 66f); click(30f, 104f); click(30f, 142f) }
        assertEquals("abc", clicks)
    }

    @Test fun switchTurnsOnWithItsThumbAsALens() {
        var on by mutableStateOf(false)
        scene({ Switch(checked = on, onCheckedChange = { on = it }) }) { click(40f, 14f) }
        assertTrue(on)
    }

    @Test fun sliderFollowsTheMouse() {
        var value by mutableStateOf(0f)
        var finished = 0
        scene({ Slider(value = value, onValueChange = { value = it }, onValueChangeFinished = { finished++ }) }) {
            press(100f, 12f); move(200f, 12f); move(400f, 12f)
            assertTrue(value > 0.9f, "value $value")
            release(400f, 12f)
        }
        assertEquals(1, finished)
    }

    @Test fun panelBendsWhatsBehindIt() {
        val plain = scene({ }) { pixels() }
        val glass = scene({ Box(Modifier.offset(50.dp, 50.dp).size(200.dp, 60.dp).prismalPanel(26.dp)) }) { pixels() }
        assertFalse(plain.contentEquals(glass))
    }

    @Test fun escAndAClickOutsideCloseADialog() {
        var open by mutableStateOf(true)
        var answer = ""
        scene({
            if (open) AlertDialog(
                onDismissRequest = { open = false }, title = { Text("Delete?") }, text = { Text("It goes.") },
                confirmButton = { Button(onClick = { answer = "yes" }) { Text("Delete") } },
            )
        }) {
            click(200f, 150f)  // on the panel: stays
            assertTrue(open)
            assertTrue(closeTopOverlay()); frames()
            assertFalse(open)
            assertFalse(closeTopOverlay())
            open = true; frames()
            click(5f, 5f)
            assertFalse(open)
        }
        assertEquals("", answer)
    }

    @Test fun aMenuOpensUnderItsButtonAndPicks() {
        var open by mutableStateOf(false)
        var picked = ""
        scene({
            Box {
                Button(onClick = { open = true }) { Text("Sort") }
                DropdownMenu(open, { open = false }) {
                    listOf("Title", "Artist").forEach { DropdownMenuItem({ Text(it) }, { open = false; picked = it }) }
                }
            }
        }) {
            click(30f, 22f)
            assertTrue(open)
            click(40f, 56f + 48f + 24f)  // the second row
        }
        assertEquals("Artist", picked)
        assertFalse(open)
    }

    private class Mouse(val scene: ImageComposeScene) {
        var time = 0L
        fun frames(n: Int = 40) = repeat(n) { time += 16_000_000; scene.render(time).close() }
        fun press(x: Float, y: Float) { scene.sendPointerEvent(PointerEventType.Move, Offset(x, y)); scene.sendPointerEvent(PointerEventType.Press, Offset(x, y)); frames(10) }
        fun move(x: Float, y: Float) { scene.sendPointerEvent(PointerEventType.Move, Offset(x, y)); frames(5) }
        fun release(x: Float, y: Float) { scene.sendPointerEvent(PointerEventType.Release, Offset(x, y)); frames() }
        fun click(x: Float, y: Float) { press(x, y); release(x, y) }
        fun pixels(): ByteArray = scene.render(time).use { org.jetbrains.skia.Bitmap.makeFromImage(it).readPixels()!! }
    }

    /** [content] in the app's setting (theme, overlays, a coloured background for the glass) in 400 × 300. */
    private fun <T> scene(content: @Composable () -> Unit, use: Mouse.() -> T): T {
        val scene = ImageComposeScene(400, 300) {
            AllMeynTheme(dark = true) {
                GlassOverlayHost {
                    val glass = rememberPrismalLayers()
                    Box(Modifier.fillMaxSize().prismalGlassLayer(glass.background)) {
                        Column { repeat(10) { Box(Modifier.size(400.dp, 30.dp).background(if (it % 2 == 0) Color.Red else Color.Blue)) } }
                    }
                    CompositionLocalProvider(LocalPrismalLayers provides glass) { content() }
                }
            }
        }
        return try { Mouse(scene).run { frames(); use() } } finally { scene.close() }
    }
}
