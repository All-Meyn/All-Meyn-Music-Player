package com.allmeyn.player.ui.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

// Windows' part of the shared Overlays.kt (Android's: app/.../ui/glass/OverlaysPlatform.kt).

private val open = mutableListOf<() -> Unit>()

/** Esc, from the window's keys: closes the topmost menu or dialog; false if none is open. */
fun closeTopOverlay(): Boolean = (open.lastOrNull() ?: return false).let { it(); true }

@Composable
internal fun OnBack(action: () -> Unit) {
    val now by rememberUpdatedState(action)
    DisposableEffect(Unit) {
        val close = { now() }
        open += close
        onDispose { open -= close }
    }
}

/** (There's no on-screen keyboard to make room for.) */
@Composable
internal fun KeyboardResizes() = Unit
