package com.allmeyn.desktop.engine

import com.allmeyn.desktop.library.DesktopLibrary
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.SongAnalysis
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.log10

/**
 * Song analysis on Windows, as on Android (playback/SongScanner.kt): the playing song and the next
 * one are analysed ahead of playback on one low-priority thread, remembered in song-analysis.tsv,
 * and handed to the player ([NativeEngine.playerSetSongSeed]) before they open or join.
 */
object SongScan {
    private val file = File(DesktopLibrary.defaultDataDir(), "song-analysis.tsv")
    private const val MAX = 4000
    private val map = object : LinkedHashMap<String, SongAnalysis>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SongAnalysis>?) = size > MAX
    }
    @Volatile private var loaded = false

    /** The settings the engine has (DspStore.apply). */
    @Volatile var params: DspParams = DspParams()
        private set

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "All-Meyn song analysis").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "All-Meyn song analysis timer").apply { isDaemon = true } }
    private var settle: ScheduledFuture<*>? = null  // (lock)
    @Volatile private var wanted: List<String> = emptyList()
    private val generation = AtomicInteger()
    private val lock = Any()
    private var handle = 0L  // the analysis running (lock)
    private var running: String? = null  // its song (lock)

    /** The songs worth analysing now (the playing one, then the next). Any thread. */
    fun request(paths: List<String>) {
        if (!NativeEngine.isReady) return
        val list = paths.distinct()
        wanted = list
        val gen = generation.incrementAndGet()
        // An analysis running for a song still wanted goes on (it's then skipped as done).
        synchronized(lock) { if (handle != 0L && running !in list) NativeEngine.analysisCancel(handle) }
        executor.execute { if (gen == generation.get()) work(gen) }
    }

    /** New settings (or ReplayGain): limiter levels are measured again once they've settled. */
    fun settingsChanged(p: DspParams = params) {
        params = p
        synchronized(lock) {
            settle?.cancel(false)
            settle = scheduler.schedule({ request(wanted) }, 2, TimeUnit.SECONDS)
        }
    }

    /** Hands [path]'s remembered analysis to the player, for the current settings. Engine thread. */
    fun seedNow(path: String) {
        if (!NativeEngine.isReady) return
        load()
        val a = synchronized(map) { map[path] } ?: return
        val p = params.copy(compare = false)
        val hold = a.holdFor(p.toNativeValues(a.clipped), p.toNativeOrder(), a.inputGain)
        NativeEngine.playerSetSongSeed(path, a.opening, if (hold != null) hold - HOLD_MARGIN_DB else 1f, a.clipped, a.inputGain)
    }

    private fun load() {
        if (loaded) return
        val read = try {
            if (file.isFile) file.readLines().mapNotNull { SongAnalysis.fromLine(it) } else emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        synchronized(map) { read.forEach { (k, v) -> map.putIfAbsent(k, v) } }
        loaded = true
    }

    private fun save() {
        val lines = synchronized(map) { map.entries.map { (k, v) -> v.toLine(k) } }
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(lines.joinToString("\n", postfix = "\n"))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }  // (Windows won't rename over a file)
        } catch (_: Exception) {
        }
    }

    private fun work(gen: Int) {
        load()
        for (path in wanted) {
            if (gen != generation.get()) return
            try {
                if (analyse(path)) save()
                seedNow(path)
            } catch (_: Exception) {
            }
        }
    }

    /** True if something new was learned. */
    private fun analyse(path: String): Boolean {
        val p = params.copy(compare = false)
        if (!p.processes) return false
        val f = File(path)
        if (!f.isFile) return false
        var a = synchronized(map) { map[path] }?.takeIf { it.size == f.length() && it.modified == f.lastModified() }
        val wantHold = p.limiterOn && !p.convActive  // (the convolution filter isn't part of the analysis)
        val h = NativeEngine.analysisOpen(path)
        if (h == 0L) return false
        synchronized(lock) { handle = h; running = path }
        try {
            if (path !in wanted) return false
            val gain = NativeEngine.analysisGain(h)
            var learned = false
            if (a == null || a.inputGain != gain) {
                val pre = if (p.enabled) p.preGainDb else 0f
                val m = NativeEngine.analysisMeasure(h, 20f * log10(gain) + pre) ?: return false
                a = SongAnalysis.fromMeasure(f.length(), f.lastModified(), m, gain)
                learned = true
            }
            if (wantHold) {
                val values = p.toNativeValues(songClipped = a.clipped)
                val order = p.toNativeOrder()
                if (a.holdFor(values, order, gain) == null) {
                    val hold = NativeEngine.analysisHold(h, values, order, gain, a.opening)
                    if (hold <= 0f) {
                        a = a.copy(holdKey = SongAnalysis.holdKey(values, order, gain), holdDb = hold)
                        learned = true
                    } else if (!learned) {
                        return false  // cancelled
                    }
                }
            }
            if (learned) synchronized(map) { map[path] = a }
            return learned
        } finally {
            synchronized(lock) {
                handle = 0L
                running = null
                NativeEngine.analysisClose(h)
            }
        }
    }

    /** The analysed limiter level is held this much lower (dB): margin for a gapless join. */
    private const val HOLD_MARGIN_DB = 0.1f
}
