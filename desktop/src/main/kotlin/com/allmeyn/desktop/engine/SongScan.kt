package com.allmeyn.desktop.engine

import com.allmeyn.player.dsp.dsdGainDb
import com.allmeyn.player.dsp.MeasuredGain
import com.allmeyn.desktop.library.DesktopLibrary
import com.allmeyn.player.dsp.AutoProfile
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.SongSettings
import com.allmeyn.player.dsp.SongAnalysis
import com.allmeyn.player.dsp.analyseSong
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Song analysis on Windows, as on Android (playback/SongScanner.kt): the playing song and the next
 * one are analysed ahead of playback on one low-priority thread, then the whole library (after each
 * library scan; songs already analysed for the current settings are skipped in a moment), remembered
 * in song-analysis.tsv, and handed to the player ([NativeEngine.playerSetSongSeed]) before they open
 * or join.
 */
object SongScan {
    private val file = File(DesktopLibrary.defaultDataDir(), "song-analysis.tsv")
    private const val MAX = 20000  // ~150 bytes each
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
    @Volatile private var library: List<String> = emptyList()

    /** The ReplayGain the player applies (Off for bit-perfect outputs); set by ReplayGainMode.apply. */
    @Volatile var replayGainMode: ReplayGainMode = ReplayGainMode.OFF

    /** Library songs looked at, of all (null = not started). */
    @Volatile var progress: Pair<Int, Int>? = null
        private set

    /** After a library scan: every song gets analysed, after the playing and next ones. */
    fun analyseLibrary(paths: List<String>) {
        library = paths
        request(wanted)
    }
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
        synchronized(lock) { if (handle != 0L && running !in list && running !in library) NativeEngine.analysisCancel(handle) }
        executor.execute { if (gen == generation.get()) work(gen) }
    }

    /** New settings (or ReplayGain): limiter levels are measured again once they've settled. */
    fun settingsChanged(p: DspParams = params) {
        params = p
        // The playing song's auto settings follow the sliders at once (DspStage::updateProfile).
        scheduler.execute { wanted.forEach { runCatching { seedNow(it) } } }
        synchronized(lock) {
            settle?.cancel(false)
            settle = scheduler.schedule({ request(wanted) }, 2, TimeUnit.SECONDS)
        }
    }

    /** Hands [path]'s remembered analysis to the player, for the current settings. Engine thread. */
    fun seedNow(path: String) {
        if (!NativeEngine.isReady) return
        load()
        val base = SongSettings.resolve(params.unheld, path)
        // Settings saved for this song or its album: the whole engine's, in place of the auto ones.
        fun own(clipped: Boolean) = if (base.ownSettings) base.toNativeValues(clipped) else null
        val a = synchronized(map) { map[path] }
        if (a == null) {
            // (not analysed yet: only settings of its own, or that it has none any more)
            NativeEngine.playerSetSongSeed(path, null, 1f, false, 1f, null, 0f, Float.NaN, own(false), base.toNativeOrder())
            return
        }
        val played = if (base.autoPerSong) AutoProfile.apply(base, a) else base  // as the song will play
        val hold = a.holdFor(played.toNativeValues(a.clipped), played.toNativeOrder(), a.inputGain)
        val auto = AutoProfile.apply(base, a).takeIf { a.currentEffects != null && !base.ownSettings }
            ?.let { floatArrayOf(it.expansionPercent, it.impactPercent, it.presencePercent, it.airPercent, if (it.enabled && it.bassOn) 1f else 0f, it.bassPercent, it.transitionDb, it.bassTransitionDb, it.impactReleaseMs) }
        // A file without ReplayGain tags: the gain from its measured loudness (NaN = none).
        val measuredDb = if (replayGainMode == ReplayGainMode.OFF) Float.NaN
        else MeasuredGain.db(path, a, replayGainMode == ReplayGainMode.ALBUM, ::analysis) ?: Float.NaN
        NativeEngine.playerSetSongSeed(
            path, a.opening, if (hold != null) hold - HOLD_MARGIN_DB else 1f, a.clipped, a.inputGain, auto, dsdGainDb(DsdPcmSetting.gain, a), measuredDb,
            own(a.clipped), base.toNativeOrder(),
        )
    }

    /** [path]'s analysis, if it has one (the Now playing "Quality" line). */
    fun analysis(path: String): SongAnalysis? = synchronized(map) { map[path] }

    /** [path]'s measured effects, which auto settings per song corrects for; null if off or not analysed yet. */
    fun effectsOf(path: String): FloatArray? = if (SongSettings.resolve(params, path).autoPerSong) analysis(path)?.currentEffects else null

    @Synchronized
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

    @Synchronized
    private fun save() {
        load()  // (never over the file before it was read)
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
                if (analyse(path, wantHold = true)) save()
                seedNow(path)
            } catch (_: Exception) {
            }
        }
        val all = library
        for ((i, path) in all.withIndex()) {
            if (gen != generation.get()) return  // a new song or new settings: those first, then the library again
            try {
                if (analyse(path, wantHold = false)) save()  // (the limiter level: when it's next to play)
            } catch (_: Exception) {
            }
            progress = i + 1 to all.size
        }
    }

    /** True if something new was learned. */
    private fun analyse(path: String, wantHold: Boolean): Boolean {
        val p = SongSettings.resolve(params, path)  // (also with the engine off: pass 1's true resolution)
        val f = File(path)
        if (!f.isFile) return false
        val h = NativeEngine.analysisOpen(path)
        if (h == 0L) return false
        synchronized(lock) { handle = h; running = path }
        try {
            if (path !in wanted && path !in library) return false
            val tagGain = NativeEngine.analysisGain(h)  // NaN: ReplayGain on, but the file has no tags
            val album = replayGainMode == ReplayGainMode.ALBUM
            val a = analyseSong(
                synchronized(map) { map[path] }, f.length(), f.lastModified(), if (tagGain.isNaN()) 1f else tagGain, p, wantHold,
                measure = { NativeEngine.analysisMeasure(h, it) },
                play = { values, order, gain, opening, from, seconds, effects -> NativeEngine.analysisPlay(h, values, order, gain, opening, from, seconds, effects) },
                // No tags: the gain from its measured loudness, as the player applies it.
                measuredGain = if (!tagGain.isNaN()) null else { an -> MeasuredGain.linear(MeasuredGain.db(path, an, album, ::analysis)) },
            ) ?: return false
            synchronized(map) { map[path] = a }
            return true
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
