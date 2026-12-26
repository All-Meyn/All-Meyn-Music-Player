package com.allmeyn.player.ui

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicLongArray

/**
 * Frames drawn on time and late from Android's own frame timing: late = the frame wasn't
 * finished by its deadline. Only while a page scrolls: the phone slows down in between, so the few frames
 * it draws then (the turning background) are "late" without anyone seeing it.
 * Android 12 and later (earlier versions don't tell the deadline).
 */
object FrameStats {
    private val counts = AtomicLongArray(2)  // all, late
    @Volatile private var scrolledAt = 0L  // System.nanoTime(), as the frames' own times

    /** On the pages: notes each step of a scroll or fling. */
    val scrolling = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed != Offset.Zero) scrolledAt = System.nanoTime()
            return Offset.Zero
        }
    }

    private val thread by lazy { HandlerThread("frame-stats").apply { start() } }

    fun watch(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 31) activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
    }

    @get:RequiresApi(31)
    private val listener by lazy {
        Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
            if (m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) - scrolledAt > 50_000_000L) return@OnFrameMetricsAvailableListener
            counts.incrementAndGet(0)
            if (m.getMetric(FrameMetrics.TOTAL_DURATION) > m.getMetric(FrameMetrics.DEADLINE)) counts.incrementAndGet(1)
        }
    }

    fun reset() { for (i in 0 until counts.length()) counts.set(i, 0) }

    fun label(): String {
        val all = counts.get(0)
        if (all < 60) return "not scrolled enough yet"
        return "%.1f %% on time while scrolling (%d frames)".format(100.0 * (all - counts.get(1)) / all, all)
    }
}

/** Settings → Appearance, in test (debug) builds only. */
@Composable
fun FrameStatsLine() {
    if (Build.VERSION.SDK_INT < 31) return
    var shown by remember { mutableStateOf(FrameStats.label()) }
    LaunchedEffect(Unit) { while (true) { shown = FrameStats.label(); delay(1_000) } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Test build · $shown", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { FrameStats.reset() }) { Text("Start over") }
    }
}
