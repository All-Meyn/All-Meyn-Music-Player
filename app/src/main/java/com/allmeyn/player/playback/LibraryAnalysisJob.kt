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
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.AllMeynApp
import com.allmeyn.player.dsp.DspSettings

/**
 * Analyses the whole library for auto settings per song (see [SongScanner], [SongAnalysis]) while the
 * phone is charging: scheduled after each library scan, at app start and when the Restoration
 * Engine's settings change; Android runs it once the phone is on the charger and stops it when it's
 * unplugged (it carries on next time). Songs already analysed for the current settings are skipped
 * in a moment, so each run continues where the last one stopped.
 */
@UnstableApi
class LibraryAnalysisJob : JobService() {

    @Volatile private var stopped = false
    private var scanner: SongScanner? = null

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val scanner = SongScanner(this).also { this.scanner = it }
        val app = application as AllMeynApp
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            var more = false
            try {
                more = run(app, scanner)
            } catch (e: Exception) {
                Log.w(TAG, "library analysis: ${e.message}")
            } finally {
                scanner.shutdown()
                if (!stopped) jobFinished(params, more)
            }
        }, "LibraryAnalysis").apply { isDaemon = true }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true  // unplugged (or Android needs the time back): carry on next time
        scanner?.cancel()
        return true
    }

    /** True if songs are left (the run's time was up). */
    private fun run(app: AllMeynApp, scanner: SongScanner): Boolean {
        val start = SystemClock.elapsedRealtime()
        // The library loads its cache in the background at app start.
        while (!app.library.state.value.loaded && !stopped && SystemClock.elapsedRealtime() - start < 30_000) Thread.sleep(200)
        val tracks = app.library.state.value.tracks
        SongAnalyses.load(this)
        if (!DspSettings.live.processes) return false
        for ((i, t) in tracks.withIndex()) {
            if (stopped) return true
            if (SystemClock.elapsedRealtime() - start > MAX_RUN_MS) return true  // (Android limits a job's time; rescheduled)
            if (scanner.analyseNow(t.uri) { !stopped }) SongAnalyses.save(this)
            LibraryAnalysis.progress = i + 1 to tracks.size
        }
        return false
    }

    private companion object {
        const val TAG = "LibraryAnalysisJob"
        const val MAX_RUN_MS = 9 * 60_000L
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
