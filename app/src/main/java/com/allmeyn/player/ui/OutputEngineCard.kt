package com.allmeyn.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.allmeyn.player.dsp.BOOST_LEVELS
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.ui.glass.FilterChip
import com.allmeyn.player.ui.glass.Switch
import kotlin.math.absoluteValue

/** The Restoration Engine screen's "Settings per output". [output] = the one in use, for people. Shared by both apps. */
class OutputEngineUi(val on: Boolean, val output: String?, val onChange: (Boolean) -> Unit)

@Composable
fun OutputEngineCard(ui: OutputEngineUi) {
    Column(Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Settings per output", Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Switch(checked = ui.on, onCheckedChange = ui.onChange)
        }
        Text(
            if (ui.on) "These settings are for ${ui.output ?: "the output in use"}. They change when the music goes somewhere else."
            else "On: your headphones, DAC and speaker each keep their own Restoration Engine settings, crossfeed and low-volume listening.",
            style = MaterialTheme.typography.bodySmall,
            color = if (ui.on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

const val BOOST_LABEL = "Loudness boost"

/** The loudness boost of the output in use ([output], for people). [limiterDb]: what its limiter takes away now. Shared by both apps. */
@Composable
fun BoostSettings(p: DspParams, output: String?, limiterDb: Float?, onLevel: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BOOST_LEVELS.forEachIndexed { i, label -> FilterChip(selected = p.boost == i, onClick = { onLevel(i) }, label = { Text(label) }) }
    }
    val small = MaterialTheme.typography.bodySmall
    Text("For ${output ?: "the output in use"} only. Every output has its own.", style = small, color = MaterialTheme.colorScheme.primary)
    if (p.boost > 0 && p.processes && limiterDb != null) {
        Text(
            if (limiterDb < -0.05f) "Turning a peak down %.1f dB".format(limiterDb.absoluteValue) else "No peak to turn down",
            style = small, color = MaterialTheme.colorScheme.primary,
        )
    }
    if (p.boost > 0 && p.enabled && p.volumeDb > 0f) {
        Text("Volume above is turned up too. Set it to 0 dB, or loud songs get squashed.", style = small, color = MaterialTheme.colorScheme.error)
    }
    Text(BOOST_NOTE, style = small)
}

private const val BOOST_NOTE =
    "For headphones that don't play loud enough. Normal makes up for what the engine turns down (Pre-gain), so music is about as " +
        "loud as with the engine off. Strong goes up to 3 dB past that and Extra up to 6 dB, with the engine on or off. Peaks are " +
        "turned down for a moment to make room, so the louder the setting, the less punch loud songs keep. While it's working, " +
        "the music isn't bit-perfect."

const val LOW_VOLUME_LABEL = "Low-volume listening"

/** What low-volume listening is doing now. [volumeKnown] = the output has a volume to follow. */
fun lowVolumeLine(p: DspParams, volumeKnown: Boolean): String = when {
    !volumeKnown -> "This output has no volume All-Meyn can read, so there's nothing to follow."
    p.lowVolumeShelfDb < 0.5f -> "At your usual volume: nothing changed"
    else -> "${"%.0f".format(p.lowVolumeDropDb)} dB below your usual volume: bass ${"%.0f".format(p.lowVolumeShelfDb)} dB stronger against the rest"
}

const val LOW_VOLUME_NOTE =
    "The quieter music plays, the less bass we hear in it. This keeps the balance as you turn down, following the ear's " +
        "measured curves (ISO 226). It lowers the rest rather than boosting the bass, so it can't clip; turn up a little to make up for it. " +
        "It counts from your usual volume: turn it to where music sounds right, then tap the button. Each output has its own. " +
        "While on, the music isn't bit-perfect."
