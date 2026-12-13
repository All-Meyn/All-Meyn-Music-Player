package com.allmeyn.player.playback

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.AllMeynApp
import com.allmeyn.player.dsp.DspSettings

/**
 * Analyses the whole library for auto settings per song (see [SongScanner], [SongAnalysis]) while the
 * phone is charging: scheduled after each library scan and at app start; Android runs it once the
 * phone is on the charger and stops it when it's unplugged (it carries on next time). A song's
 * measurement doesn't depend on the settings, so analysed songs are skipped in a moment and each
 * run continues where the last one stopped. About 2-3 s per song on a desktop core (pass 1 + a
 * 40 s section), two at a time.
 */
@UnstableApi
class LibraryAnalysisJob : JobService() {

    @Volatile private var stopped = false
    private val scanners = mutableListOf<SongScanner>()

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val app = application as AllMeynApp
        Thread({
            var more = false
            try {
                more = run(app)
            } catch (e: Exception) {
                Log.w(TAG, "library analysis: ${e.message}")
            } finally {
                synchronized(scanners) { scanners.forEach { it.shutdown() }; scanners.clear() }
                if (!stopped) {
                    jobFinished(params, false)
                    // Time's up with songs left: a new run right away (while still charging). Not
                    // jobFinished(.., true): Android's back-off doubles each time (30 s ... hours),
                    // which left most of a night's charging unused.
                    if (more) LibraryAnalysis.schedule(this)
                }
            }
        }, "LibraryAnalysis").apply { isDaemon = true }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true  // unplugged (or Android needs the time back): carry on next time
        synchronized(scanners) { scanners.forEach { it.cancel() } }
        return true
    }

    /** True if songs are left (the run's time was up). */
    private fun run(app: AllMeynApp): Boolean {
        val start = SystemClock.elapsedRealtime()
        // The library loads its cache in the background at app start.
        while (!app.library.state.value.loaded && !stopped && SystemClock.elapsedRealtime() - start < 30_000) Thread.sleep(200)
        val tracks = app.library.state.value.tracks
        SongAnalyses.load(this)
        if (!DspSettings.live.processes || tracks.isEmpty()) return false
        // Two songs at a time on normal cores (the phone is charging): Process.THREAD_PRIORITY_BACKGROUND
        // would keep it on the slow cores.
        val next = AtomicInteger(0)
        val looked = AtomicInteger(0)
        val timeUp = AtomicBoolean(false)
        val learned = AtomicInteger(0)
        val workers = List(WORKERS) {
            val scanner = SongScanner(this).also { s -> synchronized(scanners) { scanners += s } }
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE)
                while (!stopped) {
                    if (SystemClock.elapsedRealtime() - start > MAX_RUN_MS) { timeUp.set(true); break }  // (Android limits a job's time)
                    val i = next.getAndIncrement()
                    if (i >= tracks.size) break
                    if (scanner.analyseNow(tracks[i].uri) { !stopped } && learned.incrementAndGet() % SAVE_EVERY == 0) SongAnalyses.save(this)
                    LibraryAnalysis.progress = looked.incrementAndGet() to tracks.size
                }
            }, "LibraryAnalysis-$it").apply { isDaemon = true; start() }
        }
        workers.forEach { it.join() }
        if (learned.get() % SAVE_EVERY != 0) SongAnalyses.save(this)
        return timeUp.get() && next.get() < tracks.size
    }

    private companion object {
        const val TAG = "LibraryAnalysisJob"
        const val MAX_RUN_MS = 9 * 60_000L
        const val WORKERS = 2
        const val SAVE_EVERY = 10  // songs (the file is rewritten whole)
    }
}

/** Schedules [LibraryAnalysisJob] and tells the screens how far it got. */
object LibraryAnalysis {
    private const val JOB_ID = 0x51A7

    /** Songs looked at in the last run, of the library's songs (null = not run since the app started). */
    @Volatile var progress: Pair<Int, Int>? = null

    /** Runs the analysis the next time the phone is charging (replaces a pending run). */
    @OptIn(UnstableApi::class)  // (names the job class)
    fun schedule(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, LibraryAnalysisJob::class.java))
            .setRequiresCharging(true)
            .build()
        scheduler.schedule(job)
    }
}
