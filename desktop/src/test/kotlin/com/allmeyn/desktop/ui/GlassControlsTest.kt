package com.allmeyn.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import com.wexpa.liquidglass.LiquidGlassTheme
import com.wexpa.liquidglass.material3.Button
import com.wexpa.liquidglass.material3.FilterChip
import com.wexpa.liquidglass.material3.OutlinedButton
import com.wexpa.liquidglass.material3.Slider
import com.wexpa.liquidglass.material3.Switch
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Draws the glass controls the screens use. The glass library is compiled against one Material 3
 * version: with another, a control can call something that's gone, which builds but crashes when drawn.
 */
class GlassControlsTest {
    @Test fun slider() = draw { Slider(value = 0.5f, onValueChange = {}) }
    @Test fun switch() = draw { Switch(checked = true, onCheckedChange = {}) }
    @Test fun chip() = draw { FilterChip(selected = true, onClick = {}, label = { Text("On") }) }
    @Test fun buttons() = draw { Column { Button(onClick = {}) { Text("One") }; OutlinedButton(onClick = {}) { Text("Two") } } }

    private fun draw(content: @Composable () -> Unit) {
        val scene = ImageComposeScene(400, 200) { MaterialTheme { LiquidGlassTheme(dark = true) { content() } } }
        try {
            assertTrue(scene.render().width == 400)
            scene.render(16_000_000)
        } finally {
            scene.close()
        }
    }
}
