package com.allmeyn.player.playback

import android.content.Context
import android.net.Uri
import android.os.Process
import android.system.Os
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.SongSettings
import com.allmeyn.player.dsp.NativeDsp
import com.allmeyn.player.dsp.SongAnalysis
import com.allmeyn.player.dsp.MeasuredGain
import com.allmeyn.player.dsp.analyseSong
import com.allmeyn.player.library.TagReader
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Song analyses remembered across sessions (files/song-analysis.tsv), by song URI. Any thread: the
 * playback thread reads them when a song starts, the scanner writes them.
 */
object SongAnalyses {
    private const val FILE = "song-analysis.tsv"
    private const val MAX = 20000  // ~150 bytes each (3 MB)
    private val map = object : LinkedHashMap<String, SongAnalysis>(64, 0.75f, true) {  // least recently used first
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SongAnalysis>?) = size > MAX
    }
    @Volatile private var loaded = false

    fun get(uri: String): SongAnalysis? = synchronized(map) { map[uri] }

    fun put(uri: String, a: SongAnalysis) = synchronized(map) { map[uri] = a }

    /** Reads the file once (background thread). */
    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        val read = try {
            File(context.filesDir, FILE).takeIf { it.isFile }?.readLines().orEmpty().mapNotNull { SongAnalysis.fromLine(it) }
        } catch (e: Exception) {
            Log.w(TAG, "load: ${e.message}")
            emptyList()
        }
        synchronized(map) { read.forEach { (k, v) -> map.putIfAbsent(k, v) } }
        loaded = true
    }

    /** Writes the file (background threads): to a temporary file, then renamed over it. */
    @Synchronized
    fun save(context: Context) {
        // Never before it was read: that wrote only the songs learned since the app started over
        // everything remembered (settings "lost" after leaving the app).
        load(context)
        val lines = synchronized(map) { map.entries.map { (k, v) -> v.toLine(k) } }
        try {
            val tmp = File(context.filesDir, "$FILE.tmp")
            tmp.writeText(lines.joinToString("\n", postfix = "\n"))
            if (!tmp.renameTo(File(context.filesDir, FILE))) tmp.delete()
        } catch (e: Exception) {
            Log.w(TAG, "save: ${e.message}")
        }
    }

    private const val TAG = "SongAnalyses"
}

/**
 * Analyses songs ahead of playback on one low-priority background thread (see [SongAnalysis]):
 * the song playing (remembered for next time) and the next one in the queue, while the
 * Restoration Engine or an EQ processes audio. A song is read again when its file or the
 * ReplayGain applied to it changes; only the limiter level when the settings change.
 */
@UnstableApi
class SongScanner(private val context: Context) {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "SongScanner").apply { isDaemon = true }
    }
    @Volatile private var wanted: List<String> = emptyList()
    private val generation = AtomicInteger()
    private val lock = Any()
    private var handle = 0L  // the analysis running (lock)
    private var running: String? = null  // its song (lock)

    /**
     * Main thread: the songs worth analysing now, most urgent first. An analysis already running
     * goes on if its song is still wanted (it's then skipped as done), else it stops.
     */
    fun request(uris: List<String>) {
        val list = uris.distinct()
        wanted = list
        val gen = generation.incrementAndGet()
        synchronized(lock) { if (handle != 0L && running !in list) NativeDsp.analysisCancel(handle) }
        executor.execute { if (gen == generation.get()) work(gen) }
    }

    fun shutdown() {
        generation.incrementAndGet()
        cancelRunning()
        executor.shutdown()
    }

    /**
     * Analyses [uri] on the calling thread (the library job), as long as [wanted] says so; true if
     * something new was learned (saved by the caller). Stopped from another thread with [cancel].
     */
    fun analyseNow(uri: String, wanted: () -> Boolean): Boolean = try {
        analyse(uri, wantHold = false, stillWanted = wanted)  // (the limiter level: when it's next to play)
    } catch (e: Exception) {
        Log.w(TAG, "$uri: ${e.message}")
        false
    }

    /** Stops the analysis running now (any thread). */
    fun cancel() = cancelRunning()

    private fun cancelRunning() = synchronized(lock) { if (handle != 0L) NativeDsp.analysisCancel(handle) }

    private fun work(gen: Int) {
        SongAnalyses.load(context)
        for (uri in wanted) {
            if (gen != generation.get()) return
            try {
                if (analyse(uri, wantHold = true) { uri in wanted }) SongAnalyses.save(context)
            } catch (e: Exception) {
                Log.w(TAG, "$uri: ${e.message}")
            }
        }
    }

    /** True if something new was learned. */
    private fun analyse(uri: String, wantHold: Boolean, stillWanted: () -> Boolean): Boolean {
        val params = SongSettings.resolve(DspSettings.live, uri)  // (also with the engine off: pass 1's true resolution)
        val pfd = context.contentResolver.openFileDescriptor(Uri.parse(uri), "r") ?: return false
        pfd.use {
            val st = Os.fstat(pfd.fileDescriptor)
            // Opened first: the ReplayGain the players apply comes from its tags.
            val dsdHandle = NativeDsp.analysisOpen(pfd.fd, true)
            val dsd = dsdHandle != 0L
            val h = if (dsd) dsdHandle else NativeDsp.analysisOpen(pfd.fd, false)
            if (h == 0L) return false
            synchronized(lock) { handle = h; running = uri }
            try {
                if (!stillWanted()) return false
                val tags = replayGainTags(h, pfd, uri, dsd)
                val mode = ReplayGain.liveMode
                val a = analyseSong(
                    SongAnalyses.get(uri), st.st_size, st.st_mtime, ReplayGain.volumeFor(ReplayGain.pick(tags, mode)), params, wantHold,
                    measure = { NativeDsp.analysisMeasure(h, it) },
                    play = { values, order, gain, opening, from, seconds, effects -> NativeDsp.analysisPlay(h, values, order, gain, opening, from, seconds, effects) },
                    // No tags: the gain from its measured loudness, as the players apply it.
                    measuredGain = if (mode == ReplayGain.Mode.OFF || !tags.isEmpty) null else { an ->
                        MeasuredGain.linear(MeasuredGain.db(uri, an, mode == ReplayGain.Mode.ALBUM, SongAnalyses::get))
                    },
                ) ?: return false
                SongAnalyses.put(uri, a)
                return true
            } finally {
                synchronized(lock) {
                    handle = 0L
                    running = null
                    NativeDsp.analysisClose(h)
                }
            }
        }
    }

    /** The song's ReplayGain tags, as the players read them (CaptureAudioSink / DecodingDataSource). */
    private fun replayGainTags(h: Long, pfd: android.os.ParcelFileDescriptor, uri: String, dsd: Boolean): ReplayGain.Gains {
        val ext = uri.substringAfterLast('.', "").lowercase()
        val tags = if (dsd || ext == "ape" || ext == "wv") {
            TagReader.extraTags(pfd, ext)
        } else {
            TAG_KEYS.mapNotNull { k -> NativeDsp.analysisTag(h, k)?.let { k to it } }.toMap()
        }
        return ReplayGain.fromTags(tags)
    }

    private companion object {
        const val TAG = "SongScanner"
        val TAG_KEYS = listOf("replaygain_track_gain", "replaygain_album_gain", "r128_track_gain", "r128_album_gain")
    }
}
