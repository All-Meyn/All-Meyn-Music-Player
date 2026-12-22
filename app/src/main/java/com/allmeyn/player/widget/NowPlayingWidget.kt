package com.allmeyn.player.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.allmeyn.player.R
import com.allmeyn.player.playback.PlaybackService
import com.allmeyn.player.ui.ACTION_OPEN_NOW_PLAYING
import com.allmeyn.player.ui.MainActivity
import java.io.File
import java.util.concurrent.Executors

/**
 * The home-screen widget: the song playing (cover, title, artist) with previous / play-pause /
 * next. PlaybackService pushes each change ([NowPlayingWidget.show]); the widget never polls. The
 * last song is remembered, so the widget still shows it after the app or the phone restarts. Its
 * buttons work through the player's session while it's alive; with nothing to play they open the app.
 */
@UnstableApi
class NowPlayingWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val app = context.applicationContext
        worker.execute { render(app, saved(app)) }
    }

    /** What the widget shows. [active]: the player's session is alive (its buttons work). */
    data class State(val title: String, val artist: String, val art: String, val playing: Boolean, val active: Boolean)

    companion object {
        private const val PREFS = "widget"
        private val worker = Executors.newSingleThreadExecutor()
        @Volatile private var cover: Pair<String, Bitmap?>? = null  // (art path, decoded) last shown

        /** From PlaybackService: the song or play state changed. Cheap when no widget is placed. */
        fun show(context: Context, state: State) {
            val app = context.applicationContext
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("title", state.title).putString("artist", state.artist).putString("art", state.art)
                .apply()
            if (ids(app).isEmpty()) return
            worker.execute { render(app, state) }  // (the cover is decoded off the main thread)
        }

        private fun saved(context: Context): State {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return State(p.getString("title", "").orEmpty(), p.getString("artist", "").orEmpty(), p.getString("art", "").orEmpty(), playing = false, active = false)
        }

        private fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, NowPlayingWidget::class.java))

        private fun render(context: Context, s: State) {
            val ids = ids(context)
            if (ids.isEmpty()) return
            val v = RemoteViews(context.packageName, R.layout.widget_now_playing)
            v.setTextViewText(R.id.widget_title, s.title.ifBlank { context.getString(R.string.widget_idle) })
            v.setTextViewText(R.id.widget_artist, s.artist.ifBlank { context.getString(R.string.app_name) })
            val bitmap = coverFor(s.art)
            // (no cover: the plain tile behind it)
            if (bitmap != null) v.setImageViewBitmap(R.id.widget_cover, bitmap) else v.setImageViewResource(R.id.widget_cover, android.R.color.transparent)
            v.setImageViewResource(R.id.widget_play_pause, if (s.playing) R.drawable.widget_ic_pause else R.drawable.widget_ic_play)
            v.setContentDescription(R.id.widget_play_pause, context.getString(if (s.playing) R.string.widget_pause else R.string.widget_play))
            val open = openApp(context)
            v.setOnClickPendingIntent(R.id.widget_root, open)
            if (s.active) {
                v.setOnClickPendingIntent(R.id.widget_play_pause, action(context, WidgetActions.PLAY_PAUSE))
                v.setOnClickPendingIntent(R.id.widget_previous, action(context, WidgetActions.PREVIOUS))
                v.setOnClickPendingIntent(R.id.widget_next, action(context, WidgetActions.NEXT))
            } else {
                // No player running: play opens the app (to pick something, or carry on from there).
                v.setOnClickPendingIntent(R.id.widget_play_pause, open)
            }
            val skips = if (s.active) View.VISIBLE else View.GONE
            v.setViewVisibility(R.id.widget_previous, skips)
            v.setViewVisibility(R.id.widget_next, skips)
            AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
        }

        /** The cover, about 192 px (enough for the widget; RemoteViews have a size limit). */
        private fun coverFor(path: String): Bitmap? {
            if (path.isEmpty()) return null
            cover?.let { (p, b) -> if (p == path) return b }
            val b = runCatching {
                val f = File(path)
                if (!f.isFile) return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 192 && bounds.outHeight / (sample * 2) >= 192) sample *= 2
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?.let { if (it.width > 256) Bitmap.createScaledBitmap(it, 256, 256 * it.height / it.width, true) else it }
            }.getOrNull()
            cover = path to b
            return b
        }

        private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_NOW_PLAYING).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun action(context: Context, what: String): PendingIntent = PendingIntent.getBroadcast(
            context, what.hashCode(),
            Intent(context, WidgetActions::class.java).setAction(what),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** The widget's buttons: connects to the player's session for one command, then lets go. */
@UnstableApi
class WidgetActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val what = intent.action ?: return
        if (what !in setOf(PLAY_PAUSE, PREVIOUS, NEXT)) return
        val pending = goAsync()
        val app = context.applicationContext
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        val main = ContextCompat.getMainExecutor(app)
        future.addListener({
            val c = runCatching { future.get() }.getOrNull()
            if (c != null) {
                when (what) {
                    PLAY_PAUSE -> if (c.isPlaying) c.pause() else if (c.mediaItemCount > 0) {
                        if (c.playbackState == Player.STATE_IDLE) c.prepare()
                        c.play()
                    }
                    PREVIOUS -> c.seekToPrevious()
                    NEXT -> c.seekToNext()
                }
            }
            // Let the command reach the session before letting go.
            Handler(Looper.getMainLooper()).postDelayed({
                MediaController.releaseFuture(future)
                pending.finish()
            }, 500)
        }, main)
    }

    companion object {
        const val PLAY_PAUSE = "com.allmeyn.player.widget.PLAY_PAUSE"
        const val PREVIOUS = "com.allmeyn.player.widget.PREVIOUS"
        const val NEXT = "com.allmeyn.player.widget.NEXT"
    }
}
