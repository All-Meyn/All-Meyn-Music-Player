package com.allmeyn.player.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.allmeyn.player.ui.glass.Slider
import kotlin.math.roundToInt

// Shared by the Android and Windows apps (desktop/build.gradle.kts, sharedSources).

/**
 * Settings → Appearance → Glass frosting, 0 (the clearest glass that still reads well) – 100 (heavy
 * frost); [DEFAULT] (35) is the standard look. Snapshot state: all glass follows a change at once. Each
 * app loads and saves it (BackdropSettings) and sets [level] at start.
 */
object GlassFrost {
    const val DEFAULT = 35
    var level by mutableIntStateOf(DEFAULT)

    fun label(v: Int) = when (v) { 0 -> "Clearest"; DEFAULT -> "Standard"; 100 -> "Frosted"; else -> "$v %" }

    /** [from] at 0, [standard] at [DEFAULT], [to] at 100, straight lines between. */
    internal fun scale(frost: Int, from: Float, standard: Float, to: Float): Float =
        if (frost <= DEFAULT) from + (standard - from) * frost / DEFAULT
        else standard + (to - standard) * (frost - DEFAULT) / (100 - DEFAULT)
}

/** The Settings row: label, value and a 5 %-step slider (live while dragging). */
@Composable
fun GlassFrostSetting(value: Int, onChange: (Int) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Glass frosting", Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Text(GlassFrost.label(value), color = MaterialTheme.colorScheme.primary)
        }
        Text(
            "How frosted the glass buttons, menus, dialogs and sheets are: lower shows more of what's behind them " +
                "(still readable), higher blurs it more. Standard is 35 %.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = value.toFloat(), valueRange = 0f..100f, steps = 19,
            onValueChange = { v -> ((v / 5f).roundToInt() * 5).coerceIn(0, 100).let { if (it != value) onChange(it) } },
        )
    }
}
