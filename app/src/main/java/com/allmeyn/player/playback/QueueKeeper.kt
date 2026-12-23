package com.allmeyn.player.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.allmeyn.player.library.SavedQueue
import com.allmeyn.player.ui.toMediaItem
import java.io.File
import java.util.concurrent.Executors

/**
 * Keeps the queue between runs, as the Windows app does: the songs and their order (`queue.tsv`,
 * written when they change), and the song, position, shuffle and repeat (preferences; also every
 * 10 s while playing). [restore] brings it back paused; nothing is opened until Play. Main thread.
 */
@UnstableApi
class QueueKeeper(private val context: Context, private val player: ExoPlayer) : Player.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "queue") }
    private var closed = false
    private var ready = false              // restored (or nothing to restore): from here on changes are saved
    private var savedText: String? = null  // what the file holds ([io] only)

    fun restore() {
        io.execute {
            val q = read(context)
            savedText = q?.encode()
            main.post {
                if (closed) return@post
                // (something may have been started meanwhile: that wins)
                if (q != null && player.mediaItemCount == 0) {
                    val at = place(context, q)
                    player.setMediaItems(q.songs.map { it.toMediaItem() }, at.first, at.second)
                    q.order?.let { player.setShuffleOrder(QueueShuffleOrder.of(it.toIntArray())) }
                    player.shuffleModeEnabled = prefs(context).getBoolean(SHUFFLE, false)
                    player.repeatMode = repeatMode(context)
                }
                ready = true
                player.addListener(this)
                if (player.mediaItemCount > 0) { scheduleList(); savePlace() }
            }
        }
    }

    override fun onEvents(p: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) scheduleList()
        if (events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_TIMELINE_CHANGED,
            )
        ) savePlace()
    }

    private val tick = Runnable { savePlace() }
    private val listNow = Runnable { saveList() }
    private fun scheduleList() {  // (several edits in a row: written once)
        main.removeCallbacks(listNow)
        main.postDelayed(listNow, 1_000)
    }

    private fun savePlace() {
        if (!ready || player.mediaItemCount == 0) return
        prefs(context).edit()
            .putInt(INDEX, player.currentMediaItemIndex).putLong(POSITION, player.currentPosition)
            .putString(SONG, player.currentMediaItem?.mediaId)
            .putBoolean(SHUFFLE, player.shuffleModeEnabled).putInt(REPEAT, player.repeatMode)
            .apply()
        main.removeCallbacks(tick)
        if (player.isPlaying) main.postDelayed(tick, 10_000)
    }

    private fun saveList() {
        if (!ready) return
        val songs = (0 until player.mediaItemCount).map { i ->
            val item = player.getMediaItemAt(i)
            val m = item.mediaMetadata
            SavedQueue.song(
                uri = item.mediaId.ifEmpty { item.localConfiguration?.uri?.toString().orEmpty() },
                title = m.title?.toString().orEmpty(), artist = m.artist?.toString().orEmpty(), album = m.albumTitle?.toString().orEmpty(),
                albumArtist = m.albumArtist?.toString().orEmpty(), art = m.artworkUri?.takeIf { it.scheme == "file" }?.path.orEmpty(),
                trackNo = m.trackNumber ?: 0, discNo = m.discNumber ?: 0, durationMs = m.durationMs ?: 0,
            )
        }
        val order = if (player.shuffleModeEnabled) playOrder() else null
        io.execute {
            val text = if (songs.isEmpty()) null else SavedQueue(songs, order).encode()
            if (text == savedText) return@execute
            savedText = text
            val file = file(context)
            try {
                if (text == null) { file.delete(); return@execute }
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(file)) Log.e(TAG, "Couldn't replace ${file.name}")
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't save the queue", e)
            }
        }
    }

    private fun playOrder(): List<Int> {
        val t = player.currentTimeline
        val out = ArrayList<Int>(t.windowCount)
        var i = if (t.isEmpty) C.INDEX_UNSET else t.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET && out.size < t.windowCount) {
            out += i
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
        }
        return out
    }

    /** Before the player is released: the last state is saved. */
    fun close() {
        closed = true
        main.removeCallbacks(tick)
        main.removeCallbacks(listNow)
        if (ready) {
            player.removeListener(this)
            savePlace()
            main.removeCallbacks(tick)
            saveList()
        }
        io.shutdown()  // (what's queued is still written)
    }

    companion object {
        private const val TAG = "QueueKeeper"
        private const val INDEX = "index"
        private const val POSITION = "position"
        private const val SONG = "song"
        private const val SHUFFLE = "shuffle"
        private const val REPEAT = "repeat"

        private fun prefs(c: Context) = c.getSharedPreferences("queue", Context.MODE_PRIVATE)
        private fun file(c: Context) = File(c.filesDir, "queue.tsv")

        /** Whether there's a queue to go on with (a Bluetooth play button while the app is closed). */
        fun hasSaved(c: Context): Boolean = file(c).isFile

        fun read(c: Context): SavedQueue? = try {
            file(c).takeIf { it.isFile }?.let { SavedQueue.decode(it.readText()) }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read the queue", e)
            null
        }

        fun repeatMode(c: Context): Int = prefs(c).getInt(REPEAT, Player.REPEAT_MODE_OFF)
            .takeIf { it in setOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL) } ?: Player.REPEAT_MODE_OFF

        /** The song's index and position. If the list and the place don't belong together, the song counts. */
        fun place(c: Context, q: SavedQueue): Pair<Int, Long> {
            val p = prefs(c)
            val song = p.getString(SONG, null)
            val index = p.getInt(INDEX, 0)
            val at = if (q.songs.getOrNull(index)?.uri == song) index else q.songs.indexOfFirst { it.uri == song }
            return if (at >= 0) at to p.getLong(POSITION, 0).coerceAtLeast(0) else 0 to 0L
        }

        /** The saved queue for Media3 to go on with (Bluetooth / headset play while the app is closed). */
        fun resumption(c: Context): MediaItemsWithStartPosition? {
            val q = read(c) ?: return null
            val at = place(c, q)
            return MediaItemsWithStartPosition(q.songs.map { it.toMediaItem() }, at.first, at.second)
        }
    }
}
