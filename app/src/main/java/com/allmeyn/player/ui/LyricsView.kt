package com.allmeyn.player.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.allmeyn.player.library.Lyrics
import kotlinx.coroutines.delay

/**
 * The song's lyrics in place of its cover. Timed ones follow the song, the line being sung marked and
 * a third of the way down; tapping a line plays from there. Scrolling by hand stops the following for
 * a few seconds. Shared by both apps.
 */
@Composable
fun LyricsView(lyrics: Lyrics, positionMs: Long, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    val list = rememberLazyListState()
    val line = lyrics.lineAt(positionMs)
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var byHand by remember(lyrics) { mutableStateOf(false) }
    LaunchedEffect(dragged) {
        if (dragged) byHand = true
        else if (byHand) { delay(5_000); byHand = false }
    }
    LaunchedEffect(lyrics, line, byHand) {
        if (lyrics.synced && !byHand) list.animateScrollToItem(line.coerceAtLeast(0), -list.layoutInfo.viewportSize.height / 3)
    }
    LazyColumn(modifier, state = list, contentPadding = PaddingValues(vertical = 16.dp)) {
        itemsIndexed(lyrics.lines) { i, l ->
            val now = i == line
            Text(
                l.text.ifEmpty { " " },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (now) FontWeight.Bold else FontWeight.Normal,
                color = when {
                    now -> MaterialTheme.colorScheme.primary
                    lyrics.synced -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.fillMaxWidth()
                    .then(if (lyrics.synced) Modifier.clickable { byHand = false; onSeek(l.ms) } else Modifier)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

/** Now playing's switch between the cover and the lyrics; only there when the song has some. */
@Composable
fun LyricsButton(lyrics: Lyrics?, on: Boolean, onChange: (Boolean) -> Unit) {
    if (lyrics == null) return
    TextButton(onClick = { onChange(!on) }) {
        Text("Lyrics", color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
