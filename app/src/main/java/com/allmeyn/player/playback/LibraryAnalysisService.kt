package com.allmeyn.player.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.AllMeynApp
import com.allmeyn.player.R
import com.allmeyn.player.ui.MainActivity

/**
 * Analyses the library until it's done or the phone is unplugged, also when the battery is full or
 * held at a limit (which stops [LibraryAnalysisJob]). A foreground service with a quiet notification;
 * started by [LibraryAnalysis.keepGoing].
 */
@UnstableApi
class LibraryAnalysisService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    @Volatile private var pass: LibraryPass? = null
    @Volatile private var unplugged = false
    private var wakeLock: PowerManager.WakeLock? = null

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (LibraryAnalysis.powered(intent)) return
            unplugged = true
            pass?.stop()
        }
    }

    private val refresh = object : Runnable {
        override fun run() {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
            main.postDelayed(this, 5_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.analysis_channel), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
        } catch (e: IllegalStateException) {  // the app left the screen in between
            Log.i(TAG, "not allowed now: ${e.message}")
            LibraryAnalysis.scheduleJob(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker == null) begin()
        return START_NOT_STICKY  // (if Android ends it, the job looks in: LibraryAnalysis.CHECK_MS)
    }

    private fun begin() {
        // The screen is off most of the time: the CPU has to stay awake. (Released in onDestroy.)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "allmeyn:analysis")
            .apply { acquire(24 * 3600_000L) }
        ContextCompat.registerReceiver(this, battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        main.postDelayed(refresh, 5_000)
        val app = application as AllMeynApp
        worker = Thread({
            try {
                do {
                    again = false
                    val p = LibraryPass(app, Long.MAX_VALUE).also { pass = it }
                    if (unplugged) p.stop()
                    p.run()
                } while (again && !unplugged)
            } catch (e: Exception) {
                Log.w(TAG, "library analysis: ${e.message}")
            }
            main.post {
                // Unplugged: on again with the charger. Done: only a last look for changed files, also then.
                LibraryAnalysis.scheduleJob(this, if (unplugged) 0 else LibraryAnalysis.CHECK_MS)
                stopSelf()
            }
        }, "LibraryAnalysisService").apply { isDaemon = true; start() }
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacks(refresh)
        if (worker != null) unregisterReceiver(battery)
        pass?.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val (done, total) = LibraryAnalysis.progress ?: (0 to 0)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.media3_notification_small_icon)
            .setContentTitle(getString(R.string.analysis_title))
            .setContentText(if (total > 0) getString(R.string.analysis_progress, done, total) else getString(R.string.analysis_until))
            .setProgress(total, done, total == 0)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        private const val TAG = "LibraryAnalysisService"
        private const val CHANNEL = "analysis"
        private const val NOTIFICATION_ID = 0x51A8

        @Volatile var running = false
            private set

        /** The library changed while it runs: over the songs once more. */
        @Volatile var again = false
    }
}
