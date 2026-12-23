package com.allmeyn.player.playback

import android.content.Context
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver

/**
 * Play on a headset, car or Bluetooth speaker while the app is closed: starts the player, which
 * goes on with the saved queue (LibraryBrowser.onPlaybackResumption). Without one there's nothing
 * to play, so the service isn't started.
 */
@UnstableApi
class ResumeReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean = QueueKeeper.hasSaved(context)
}
