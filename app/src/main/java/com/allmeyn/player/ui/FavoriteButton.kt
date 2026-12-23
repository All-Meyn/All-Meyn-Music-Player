package com.allmeyn.player.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.allmeyn.player.library.SongHistory

/** Favorites and play history, for song menus and Now playing. Provided by each app's root. */
val LocalSongHistory = staticCompositionLocalOf<SongHistory?> { null }

/** Now playing's favorite switch. Shared by both apps. (U+FE0E: a plain heart, not an emoji.) */
@Composable
fun FavoriteButton(uri: String) {
    val history = LocalSongHistory.current ?: return
    if (uri.isEmpty()) return
    val records by history.state.collectAsState()
    val on = (records[uri]?.favorite ?: 0) > 0
    TextButton(onClick = { history.setFavorite(uri, !on) }) {
        Text(
            if (on) "\u2665\uFE0E Favorite" else "\u2661\uFE0E Favorite",
            color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
