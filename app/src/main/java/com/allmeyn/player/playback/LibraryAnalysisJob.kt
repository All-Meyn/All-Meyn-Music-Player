package com.allmeyn.player.playback

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.AllMeynApp
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.SongAnalysis

/**
 * Starts the analysis of the library for auto settings per song (see [SongScanner], [SongAnalysis])
 * when the phone is put on the charger. It hands over to [LibraryAnalysisService] if Android lets it,
 * which goes on for as long as the phone is plugged in; else it does the work itself for as long as
 * the job may run. Android's "charging" means the battery level is rising (or 90 % and up): a phone
 * that stops charging at 80 % is "discharging" as soon as it drops to 79 %, plugged in or not, and
 * the job is stopped until the level rises again.
 */
@UnstableApi
class LibraryAnalysisJob : JobService() {

    @Volatile private var pass: LibraryPass? = null
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val app = application as AllMeynApp
        Thread({
            var more = false
            var handedOver = false
            try {
                LibraryAnalysis.awaitLibrary(app) { stopped }
                handedOver = !stopped && LibraryAnalysis.keepGoing(app)
                if (!handedOver && !stopped) {
                    val p = LibraryPass(app, MAX_RUN_MS).also { pass = it }
                    if (stopped) p.stop()
                    more = p.run()
                }
            } catch (e: Exception) {
                Log.w(TAG, "library analysis: ${e.message}")
            } finally {
                pass = null
                if (!stopped) {
                    jobFinished(params, false)
                    // Time's up with songs left: a new run right away (while still charging). Not
                    // jobFinished(.., true): Android's back-off doubles each time (30 s ... hours),
                    // which left most of a night's charging unused.
                    if (handedOver) LibraryAnalysis.scheduleJob(this, LibraryAnalysis.CHECK_MS) else if (more) LibraryAnalysis.scheduleJob(this)
                }
            }
        }, "LibraryAnalysis").apply { isDaemon = true }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true  // unplugged, "not charging" (see above), or Android needs the time back
        pass?.stop()
        // Still plugged in: the service goes on, if Android allows it now. Else the job carries on next time.
        return !LibraryAnalysis.keepGoing(application as AllMeynApp)
    }

    private companion object {
        const val TAG = "LibraryAnalysisJob"
        const val MAX_RUN_MS = 9 * 60_000L
    }
}

/**
 * One run over the library's songs, for at most [maxMs]. A song's measurement doesn't depend on the
 * settings, so analysed songs are skipped in a moment and each run continues where the last one
 * stopped. About 4-5 s per song on a desktop core (pass 1 + a 40 s section twice), two at a time.
 */
@UnstableApi
class LibraryPass(private val app: AllMeynApp, private val maxMs: Long) {
    @Volatile private var stopped = false
    private val scanners = mutableListOf<SongScanner>()

    /** Any thread: ends the run soon. */
    fun stop() {
        stopped = true
        synchronized(scanners) { scanners.forEach { it.cancel() } }
    }

    /** Blocks until done or stopped; true if songs are left because the time was up. */
    fun run(): Boolean = try {
        analyse()
    } finally {
        synchronized(scanners) { scanners.forEach { it.shutdown() }; scanners.clear() }
    }

    private fun analyse(): Boolean {
        val start = SystemClock.elapsedRealtime()
        SongAnalyses.load(app)
        val songs = LibraryAnalysis.songs(app)
        if (songs.isEmpty()) return false  // (the true resolution is measured with the engine off too)
        // Two songs at a time on normal cores (the phone is plugged in): Process.THREAD_PRIORITY_BACKGROUND
        // would keep it on the slow cores.
        val next = AtomicInteger(0)
        val looked = AtomicInteger(0)
        val timeUp = AtomicBoolean(false)
        val learned = AtomicInteger(0)
        val workers = List(WORKERS) {
            val scanner = SongScanner(app).also { s -> synchronized(scanners) { scanners += s } }
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE)
                while (!stopped) {
                    if (SystemClock.elapsedRealtime() - start > maxMs) { timeUp.set(true); break }  // (Android limits a job's time)
                    val i = next.getAndIncrement()
                    if (i >= songs.size) break
                    if (scanner.analyseNow(songs[i]) { !stopped }) {
                        if (learned.incrementAndGet() % SAVE_EVERY == 0) SongAnalyses.save(app)
                    }
                    if (!stopped) LibraryAnalysis.looked(songs[i])
                    LibraryAnalysis.progress = looked.incrementAndGet() to songs.size
                }
            }, "LibraryAnalysis-$it").apply { isDaemon = true; start() }
        }
        workers.forEach { it.join() }
        if (learned.get() % SAVE_EVERY != 0) SongAnalyses.save(app)
        return timeUp.get() && next.get() < songs.size
    }

    private companion object {
        const val WORKERS = 2
        const val SAVE_EVERY = 10  // songs (the file is rewritten whole)
    }
}

/** Runs the library's analysis ([LibraryAnalysisJob], [LibraryAnalysisService]) and tells the screens how far it got. */
@OptIn(UnstableApi::class)  // (the app, job and service classes)
object LibraryAnalysis {
    private const val JOB_ID = 0x51A7
    private const val TAG = "LibraryAnalysis"

    /** While the service runs, the job looks in this often: it takes over if Android ended the service. */
    const val CHECK_MS = 30 * 60_000L

    /** Plugged in, but the battery is lower than this (a weak charger): the job's turn, once it charges. */
    private const val MIN_BATTERY_PERCENT = 20

    /** Songs looked at in the last run, of the library's songs (null = not run since the app started). */
    @Volatile var progress: Pair<Int, Int>? = null

    /** Songs looked at since the app started: one that can't be analysed isn't work left. */
    private val seen = HashSet<String>()

    /** The emulator test's songs, in place of the library's. */
    @Volatile internal var testSongs: List<String>? = null

    internal fun songs(app: AllMeynApp): List<String> = testSongs ?: app.library.state.value.tracks.map { it.uri }

    internal fun looked(uri: String) { synchronized(seen) { seen += uri } }

    /** Runs the analysis the next time the phone is charging (replaces a pending run). */
    fun schedule(context: Context) {
        if (LibraryAnalysisService.running) LibraryAnalysisService.again = true else scheduleJob(context)
    }

    internal fun scheduleJob(context: Context, afterMs: Long = 0) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, LibraryAnalysisJob::class.java))
            .setRequiresCharging(true)
        if (afterMs > 0) job.setMinimumLatency(afterMs)
        scheduler.schedule(job.build())
    }

    /** Any thread: [keepGoing] once the library is there (the app was opened, or the phone plugged in). */
    fun check(app: AllMeynApp) {
        if (LibraryAnalysisService.running || !powered(app)) return
        Thread({
            awaitLibrary(app) { false }
            if (keepGoing(app)) scheduleJob(app, CHECK_MS)
        }, "LibraryAnalysis-check").apply { isDaemon = true }.start()
    }

    /** Background thread: the library's cache is read at app start; waits up to 30 s for it. */
    internal fun awaitLibrary(app: AllMeynApp, stopped: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        while (!app.library.state.value.loaded && !stopped() && SystemClock.elapsedRealtime() - start < 30_000) Thread.sleep(200)
        SongAnalyses.load(app)
    }

    /**
     * Plugged in with songs left: starts [LibraryAnalysisService] (true = it's running). Android 12+
     * allows that while the app is on screen, or any time once it may use the battery freely
     * ([unrestricted]); otherwise false.
     */
    internal fun keepGoing(app: AllMeynApp): Boolean {
        if (LibraryAnalysisService.running) return true
        if (!powered(app) || left(app) == 0) return false
        return try {
            ContextCompat.startForegroundService(app, Intent(app, LibraryAnalysisService::class.java))
            true
        } catch (e: IllegalStateException) {  // ForegroundServiceStartNotAllowedException
            Log.i(TAG, "service not allowed now: ${e.message}")
            false
        }
    }

    /** Songs still to analyse, as far as the remembered analyses tell (the files aren't opened). */
    internal fun left(app: AllMeynApp): Int {
        val p = DspSettings.live
        val done = synchronized(seen) { seen.toHashSet() }
        return songs(app).count { it !in done && SongAnalysis.workLeft(SongAnalyses.get(it), p) }
    }

    /** On the charger, whatever the battery does, and not running down. */
    private fun powered(context: Context): Boolean =
        powered(ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED))

    /** The same from ACTION_BATTERY_CHANGED's [battery] intent. */
    internal fun powered(battery: Intent?): Boolean {
        if (battery == null) return false
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        return battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 && level >= MIN_BATTERY_PERCENT
    }
}
