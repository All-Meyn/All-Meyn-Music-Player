package com.allmeyn.player.ui

import androidx.compose.foundation.layout.Box
import com.allmeyn.player.ui.glass.DropdownMenu
import com.allmeyn.player.ui.glass.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.allmeyn.player.playback.SleepTimer
import kotlinx.coroutines.delay

/** Now playing's sleep timer: what's left of it, and a menu to set or stop it. Shared by both apps. */
@Composable
fun SleepTimerButton(modifier: Modifier = Modifier) {
    val sleep by SleepTimer.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf(SleepTimer.label(sleep)) }
    LaunchedEffect(sleep) {
        while (true) {
            label = SleepTimer.label(sleep)
            if (sleep?.endAt == null) break  // (nothing counting down)
            delay(500)
        }
    }
    Box(modifier) {
        TextButton(onClick = { open = true }) {
            Text(label, color = if (sleep != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (sleep != null) DropdownMenuItem(text = { Text("Turn off") }, onClick = { open = false; SleepTimer.cancel() })
            SleepTimer.MINUTES.forEach { m ->
                DropdownMenuItem(text = { Text("$m minutes") }, onClick = { open = false; SleepTimer.start(m) })
            }
            DropdownMenuItem(text = { Text("End of this song") }, onClick = { open = false; SleepTimer.atSongEnd() })
        }
    }
}
