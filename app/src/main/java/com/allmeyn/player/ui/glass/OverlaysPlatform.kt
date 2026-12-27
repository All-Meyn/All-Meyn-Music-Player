package com.allmeyn.player.ui.glass

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

// Android's part of Overlays.kt (Windows': desktop/.../ui/glass/OverlaysPlatform.kt).

@Composable
internal fun OnBack(action: () -> Unit) = BackHandler(onBack = action)

/**
 * While a dialog is open the keyboard takes room from it, so its buttons stay in reach. (Otherwise Android
 * slides the whole window up just far enough to show the text field, which suits the pages.)
 */
@Composable
internal fun KeyboardResizes() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val before = window.attributes.softInputMode
        @Suppress("DEPRECATION")  // (still what makes the keyboard's insets arrive)
        window.setSoftInputMode((before and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { window.setSoftInputMode(before) }
    }
}
