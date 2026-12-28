package com.allmeyn.desktop.ui
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.*
import com.allmeyn.player.dsp.*
import com.allmeyn.player.ui.HeadphoneEqEditor
import com.allmeyn.player.ui.glass.GlassOverlayHost
import org.jetbrains.skia.*
import java.util.Base64
import kotlin.test.Test
@OptIn(ExperimentalComposeUiApi::class)
class ShotsTest {
    @Test fun shots() {
        val types = EqFilterType.entries
        val eq = EqProfile(bands = listOf(EqBand(types[0], 20000f, -12.5f, 10.25f), EqBand(types[2], 10500f, -30f, 0.71f), EqBand(types[4], 105f, 0f, 0.71f)))
        for ((n, w) in listOf("l296" to 296, "d480" to 480, "d640" to 640)) {
            val scene = ImageComposeScene(w * 2, 1700, Density(2f)) {
                AllMeynTheme(true) { GlassOverlayHost { CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        HeadphoneEqEditor(true, eq, emptyList(), emptyList(), {}, {}, {}, {}, {}, {}, {}, { emptyList() }, null)
                    } } } } }
            var t = 0L; repeat(20) { t += 16_000_000; scene.render(t).close() }
            println("SHOTS $n")
            Base64.getEncoder().encodeToString(scene.render(t).encodeToData(EncodedImageFormat.JPEG, 80)!!.bytes).chunked(1000).forEach { println("IMG w$n $it") }
            scene.close()
        }
    }
}
