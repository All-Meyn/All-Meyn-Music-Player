package com.allmeyn.player.ui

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
import com.allmeyn.player.dsp.DspParams
import com.wexpa.liquidglass.material3.Switch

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
