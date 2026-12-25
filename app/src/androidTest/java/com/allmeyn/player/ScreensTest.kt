package com.allmeyn.player

import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.playback.PlaybackService
import com.allmeyn.player.ui.GlassLook
import com.allmeyn.player.ui.GlassTrial
import com.allmeyn.player.ui.MainActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Opens the app's main screens while a song plays, and switches the Restoration Engine on and off
 * from the mini player: a screen that can't be drawn (e.g. a library that doesn't match) crashes here.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val main = Handler(Looper.getMainLooper())

    @Test fun screensOpenAndEngineSwitchesWhilePlaying() = screensOpen(GlassLook.CURRENT)

    /** The trial's other looks. */
    @Test fun screensOpenWithHaze() = screensOpen(GlassLook.HAZE)
    @Test fun screensOpenWithPrismal() = screensOpen(GlassLook.PRISMAL)

    private fun screensOpen(look: GlassLook) {
        sync { GlassTrial.set(context, look) }
        // (Android's own question would cover the app.)
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, "android.permission.POST_NOTIFICATIONS")
        val file = File(context.filesDir, "clip24.flac")
        instrumentation.context.assets.open(file.name).use { i -> file.outputStream().use { i.copyTo(it) } }
        DspSettings.update(context) { DspParams() }
        // (not startActivitySync: it waits for the screen to stop moving, which a slow emulator may not manage)
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        lateinit var controller: MediaController
        val connected = CountDownLatch(1)
        main.post {
            val f = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
            f.addListener({ controller = f.get(); connected.countDown() }, { main.post(it) })
        }
        assertTrue("no controller", connected.await(60, TimeUnit.SECONDS))
        try {
            sync {
                controller.setMediaItem(MediaItem.Builder().setMediaId("t").setUri(Uri.fromFile(file))
                    .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle("clip24").build()).build())
                controller.repeatMode = Player.REPEAT_MODE_ONE
                controller.prepare()
                controller.play()
            }
            // (a slow emulator may take a while to start the first song)
            val until = System.currentTimeMillis() + 30_000
            var state = ""
            while (System.currentTimeMillis() < until) {
                var playing = false
                sync {
                    playing = controller.isPlaying
                    state = "items ${controller.mediaItemCount}, state ${controller.playbackState}, playWhenReady ${controller.playWhenReady}, " +
                        "suppressed ${controller.playbackSuppressionReason}, connected ${controller.isConnected}, error ${controller.playerError?.cause}"
                }
                if (playing) break
                Thread.sleep(300)
            }
            sync { assertTrue("the song didn't start: $state", controller.isPlaying) }
            press("Restoration Engine", AccessibilityNodeInfo.ACTION_CLICK)  // the mini player's button: on
            Thread.sleep(4000)
            assertTrue("the button didn't switch the engine on", DspSettings.live.enabled)
            assertNotNull("the engine didn't run", DspSettings.meters)
            press("Restoration Engine", AccessibilityNodeInfo.ACTION_LONG_CLICK)  // held: its screen
            back()
            press("Settings", AccessibilityNodeInfo.ACTION_CLICK)
            back()
            // The mini player's own press opens Now playing.
            press(null, AccessibilityNodeInfo.ACTION_CLICK)
            press("Restoration Engine", AccessibilityNodeInfo.ACTION_CLICK)  // off again, from Now playing
            Thread.sleep(2000)
            assertTrue("the button didn't switch the engine off", !DspSettings.live.enabled)
            sync { assertNull(controller.playerError); assertTrue("stopped playing", controller.isPlaying) }
        } finally {
            sync { controller.stop(); controller.release() }
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            DspSettings.update(context) { DspParams() }
        }
    }

    private fun back() {
        instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        Thread.sleep(1500)
    }

    /** Presses what's described as [name] (null: the mini player's title) and lets the next screen draw. */
    private fun press(name: String?, action: Int) {
        val end = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < end) {
            find(instrumentation.uiAutomation.rootInActiveWindow, name, action)?.let {
                if (it.performAction(action)) { Thread.sleep(2500); return }
            }
            Thread.sleep(300)
        }
        val seen = StringBuilder(); list(instrumentation.uiAutomation.rootInActiveWindow, seen)
        throw AssertionError("nothing to press: ${name ?: "mini player"}. On screen: $seen")
    }

    private fun find(n: AccessibilityNodeInfo?, name: String?, action: Int): AccessibilityNodeInfo? {
        if (n == null) return null
        if (n.actionList.any { it.id == action } && if (name != null) described(n, name) else contains(n, "clip24")) {
            // The innermost one.
            for (i in 0 until n.childCount) find(n.getChild(i), name, action)?.let { return it }
            return n
        }
        for (i in 0 until n.childCount) find(n.getChild(i), name, action)?.let { return it }
        return null
    }

    private fun described(n: AccessibilityNodeInfo, name: String): Boolean =
        n.contentDescription?.toString() == name || (0 until n.childCount).any { i -> n.getChild(i)?.let { !it.isClickable && described(it, name) } == true }

    private fun contains(n: AccessibilityNodeInfo, text: String): Boolean =
        n.text?.contains(text) == true || (0 until n.childCount).any { i -> n.getChild(i)?.let { contains(it, text) } == true }

    private fun list(n: AccessibilityNodeInfo?, out: StringBuilder) {
        if (n == null) return
        val s = listOfNotNull(n.text, n.contentDescription).joinToString("/")
        if (s.isNotEmpty() || n.isClickable) out.append(if (n.isClickable) "[$s] " else "$s; ")
        for (i in 0 until n.childCount) list(n.getChild(i), out)
    }

    private fun sync(block: () -> Unit) {
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        main.post { try { block() } catch (t: Throwable) { failure = t } finally { done.countDown() } }
        // (the emulator has no GPU: one frame of glass can take several seconds)
        if (!done.await(60, TimeUnit.SECONDS)) {
            // (a few looks: where it is each time tells a freeze from slow drawing)
            val at = (1..3).joinToString("\n--\n") { Thread.sleep(700); Looper.getMainLooper().thread.stackTrace.take(30).joinToString("\n") }
            throw AssertionError("the main thread is stuck (now done: ${done.count == 0L}) at\n$at")
        }
        failure?.let { throw it }
    }
}
