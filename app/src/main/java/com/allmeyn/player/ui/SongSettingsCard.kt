package com.allmeyn.player.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.allmeyn.player.dsp.SongSettings

/** For the Restoration Engine screen: the song playing, whether it has saved settings, and what to do about them. */
class SongSettingsUi(val scope: SongSettings.Scope?, val onSave: (SongSettings.Scope) -> Unit, val onRemove: () -> Unit)

/** Saving the engine's settings for the song playing or its album. Shared by both apps. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SongSettingsCard(ui: SongSettingsUi) {
    Column(Modifier.padding(top = 8.dp)) {
        Text("Your settings for this song", fontWeight = FontWeight.Medium)
        Text(
            when (ui.scope) {
                null -> "Keep the settings as they are now for this song or its album, instead of the usual ones."
                SongSettings.Scope.SONG -> "Saved for this song. Changes below are saved for it, not for other songs."
                SongSettings.Scope.ALBUM -> "Saved for this album. Changes below are saved for its songs, not for other albums."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (ui.scope != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow {
            if (ui.scope != SongSettings.Scope.SONG) TextButton(onClick = { ui.onSave(SongSettings.Scope.SONG) }) { Text("Save for this song") }
            if (ui.scope == null) TextButton(onClick = { ui.onSave(SongSettings.Scope.ALBUM) }) { Text("Save for this album") }
            if (ui.scope != null) TextButton(onClick = ui.onRemove) { Text("Remove") }
        }
    }
}
