package com.allmeyn.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.foundation.window.WindowDraggableArea
import com.allmeyn.desktop.engine.PlayState
import java.util.prefs.Preferences

/**
 * The mini player: a small window that stays on top of the others, with the song, its progress and
 * previous / play-pause / next. Dragged anywhere by its body (it remembers where); the expand button
 * (or a click on the cover) brings the full window back. Closing it from the taskbar quits like the
 * full window does ([onCloseRequest]).
 */
@Composable
fun MiniPlayerWindow(
    player: PlayerController,
    dark: Boolean,
    icon: Painter?,
    onKeyEvent: (KeyEvent) -> Boolean,
    onExpand: () -> Unit,
    onCloseRequest: () -> Unit,
) {
    val prefs = remember { Preferences.userRoot().node("com/allmeyn/desktop") }
    val state = rememberWindowState(
        size = DpSize(420.dp, 112.dp),
        position = prefs.get(KEY_POSITION, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 2 }
            ?.let { (x, y) -> WindowPosition(x.dp, y.dp) }
            ?: WindowPosition(Alignment.BottomEnd),
    )
    Window(
        onCloseRequest = onCloseRequest,
        title = "All-Meyn Player",
        icon = icon,
        state = state,
        undecorated = true,
        transparent = true,
        resizable = false,
        alwaysOnTop = true,
        onKeyEvent = onKeyEvent,
    ) {
        // Remember where it was dragged to.
        LaunchedEffect(state) {
            snapshotFlow { state.position }.collect { p ->
                if (p is WindowPosition.Absolute) prefs.put(KEY_POSITION, "${p.x.value},${p.y.value}")
            }
        }
        AllMeynTheme(dark) {
            val track = player.current
            WindowDraggableArea {
                Box(
                    Modifier.fillMaxSize().padding(4.dp).clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Row(Modifier.fillMaxSize().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(track?.art.orEmpty(), 84.dp, Modifier.clickable(onClick = onExpand))
                        Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                            Text(
                                track?.title ?: "Nothing playing", fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                track?.artist.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val duration = player.durationMs.coerceAtLeast(1)
                            LinearProgressIndicator(
                                progress = { (player.positionMs.toFloat() / duration).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp).height(3.dp),
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                val color = MaterialTheme.colorScheme.onSurface
                                IconButton(onClick = player::previous, enabled = track != null, modifier = Modifier.size(36.dp)) {
                                    ControlGlyph(ControlIcon.PREVIOUS, color, 14.dp)
                                }
                                FilledIconButton(onClick = player::togglePlay, enabled = track != null, modifier = Modifier.size(36.dp)) {
                                    ControlGlyph(if (player.state == PlayState.PLAYING) ControlIcon.PAUSE else ControlIcon.PLAY, MaterialTheme.colorScheme.onPrimary, 14.dp)
                                }
                                IconButton(
                                    onClick = player::next,
                                    enabled = track != null && QueueOrder.manualNext(player.index, player.queue.size, player.repeat) != null,
                                    modifier = Modifier.size(36.dp),
                                ) { ControlGlyph(ControlIcon.NEXT, color, 14.dp) }
                            }
                        }
                        IconButton(onClick = onExpand, modifier = Modifier.align(Alignment.Top).size(32.dp)) {
                            ControlGlyph(ControlIcon.EXPAND, MaterialTheme.colorScheme.onSurfaceVariant, 12.dp)
                        }
                    }
                }
            }
        }
    }
}

private const val KEY_POSITION = "miniPlayerPosition"
