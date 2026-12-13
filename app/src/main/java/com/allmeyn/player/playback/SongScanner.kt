package com.allmeyn.player.playback

import android.content.Context
import android.net.Uri
import android.os.Process
import android.system.Os
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.NativeDsp
import com.allmeyn.player.dsp.SongAnalysis
import com.allmeyn.player.library.TagReader
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.log10

/**
 * Song analyses remembered across sessions (files/song-analysis.tsv), by song URI. Any thread: the
 * playback thread reads them when a song starts, the scanner writes them.
 */
object SongAnalyses {
    private const val FILE = "song-analysis.tsv"
    private const val MAX = 4000  // ~150 bytes each
    private val map = object : LinkedHashMap<String, SongAnalysis>(64, 0.75f, true) {  // least recently used first
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SongAnalysis>?) = size > MAX
    }
    @Volatile private var loaded = false

    fun get(uri: String): SongAnalysis? = synchronized(map) { map[uri] }

    fun put(uri: String, a: SongAnalysis) = synchronized(map) { map[uri] = a }

    /** Reads the file once (background thread). */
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

    /** Writes the file (background thread): to a temporary file, then renamed over it. */
    fun save(context: Context) {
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
 * ReplayGain applied to it changes; only the limiter pass when the settings change.
 * About 10-20 % of a song's length on a phone core (both passes).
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

    private fun cancelRunning() = synchronized(lock) { if (handle != 0L) NativeDsp.analysisCancel(handle) }

    private fun work(gen: Int) {
        SongAnalyses.load(context)
        for (uri in wanted) {
            if (gen != generation.get()) return
            try {
                if (analyse(uri)) SongAnalyses.save(context)
            } catch (e: Exception) {
                Log.w(TAG, "$uri: ${e.message}")
            }
        }
    }

    /** True if something new was learned. */
    private fun analyse(uri: String): Boolean {
        val params = DspSettings.live.copy(compare = false)
        if (!params.processes) return false
        val pfd = context.contentResolver.openFileDescriptor(Uri.parse(uri), "r") ?: return false
        pfd.use {
            val st = Os.fstat(pfd.fileDescriptor)
            var a = SongAnalyses.get(uri)?.takeIf { it.size == st.st_size && it.modified == st.st_mtime }
            val wantHold = params.limiterOn && !params.convActive  // (the convolution filter isn't part of the analysis)
            // Opened first: the ReplayGain the players apply comes from its tags.
            val dsdHandle = NativeDsp.analysisOpen(pfd.fd, true)
            val dsd = dsdHandle != 0L
            val h = if (dsd) dsdHandle else NativeDsp.analysisOpen(pfd.fd, false)
            if (h == 0L) return false
            synchronized(lock) { handle = h; running = uri }
            try {
                if (uri !in wanted) return false
                val gain = replayGain(h, pfd, uri, dsd)
                var learned = false
                if (a == null || a.inputGain != gain) {
                    val pre = if (params.enabled) params.preGainDb else 0f
                    val m = NativeDsp.analysisMeasure(h, 20f * log10(gain) + pre) ?: return false
                    a = SongAnalysis.fromMeasure(st.st_size, st.st_mtime, m, gain)
                    learned = true
                }
                if (wantHold) {
                    val values = params.toNativeValues(songClipped = a.clipped)
                    val order = params.toNativeOrder()
                    if (a.holdFor(values, order, gain) == null) {
                        val hold = NativeDsp.analysisHold(h, values, order, gain, a.opening)
                        if (hold <= 0f) {
                            a = a.copy(holdKey = SongAnalysis.holdKey(values, order, gain), holdDb = hold)
                            learned = true
                        } else if (!learned) {
                            return false  // cancelled
                        }
                    }
                }
                if (learned) SongAnalyses.put(uri, a)
                return learned
            } finally {
                synchronized(lock) {
                    handle = 0L
                    running = null
                    NativeDsp.analysisClose(h)
                }
            }
        }
    }

    /** The linear ReplayGain the players apply to this song (CaptureAudioSink / DecodingDataSource). */
    private fun replayGain(h: Long, pfd: android.os.ParcelFileDescriptor, uri: String, dsd: Boolean): Float {
        val ext = uri.substringAfterLast('.', "").lowercase()
        val tags = if (dsd || ext == "ape" || ext == "wv") {
            TagReader.extraTags(pfd, ext)
        } else {
            TAG_KEYS.mapNotNull { k -> NativeDsp.analysisTag(h, k)?.let { k to it } }.toMap()
        }
        return ReplayGain.volumeFor(ReplayGain.pick(ReplayGain.fromTags(tags), ReplayGain.liveMode))
    }

    private companion object {
        const val TAG = "SongScanner"
        val TAG_KEYS = listOf("replaygain_track_gain", "replaygain_album_gain", "r128_track_gain", "r128_album_gain")
    }
}
