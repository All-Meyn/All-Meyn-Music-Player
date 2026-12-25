package com.allmeyn.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.playback.PlaybackService
import com.allmeyn.player.ui.MainActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The whole app (screens, service, engine): the Restoration Engine switched on and off while a song plays. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class EngineSwitchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val main = Handler(Looper.getMainLooper())

    @Test fun switchedWhileFloatAudioPlays() = switchWhilePlaying("clip24.flac")

    @Test fun switchedWhileIntegerAudioPlays() = switchWhilePlaying("clip16.ape")

    private fun switchWhilePlaying(name: String) {
        val file = File(context.filesDir, name)
        instrumentation.context.assets.open(name).use { i -> file.outputStream().use { i.copyTo(it) } }
        DspSettings.update(context) { DspParams() }
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        lateinit var controller: MediaController
        val connected = CountDownLatch(1)
        main.post {
            val f = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
            f.addListener({ controller = f.get(); connected.countDown() }, { main.post(it) })
        }
        assertTrue("no controller", connected.await(20, TimeUnit.SECONDS))
        try {
            sync {
                controller.setMediaItem(MediaItem.Builder().setMediaId("t").setUri(Uri.fromFile(file)).build())
                controller.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                controller.prepare()
                controller.play()
            }
            Thread.sleep(4000)
            // The RE button on the mini player: tap = on.
            val tapped = press(AccessibilityNodeInfo.ACTION_CLICK)
            if (!tapped) sync { DspSettings.update(context) { it.copy(enabled = true) } }
            Thread.sleep(5000)
            assertTrue("engine on", DspSettings.live.enabled)
            assertNotNull("engine didn't run", DspSettings.meters)
            // Hold = its screen, with everything that shows while it's on.
            press(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            Thread.sleep(3000)
            repeat(3) { n ->
                sync { DspSettings.update(context) { it.copy(enabled = n % 2 == 1) } }
                Thread.sleep(1500)
            }
            sync { assertNull(controller.playerError); assertTrue("stopped playing", controller.isPlaying) }
            assertTrue("no RE button found to press", tapped)
        } finally {
            sync { controller.stop(); controller.release(); activity.finish() }
            DspSettings.update(context) { DspParams() }
        }
    }

    /** Presses the button described as "Restoration Engine", as a finger or a screen reader would. */
    private fun press(action: Int): Boolean {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            find(root, action)?.let { return it.performAction(action) }
            Thread.sleep(300)
        }
        return false
    }

    private fun find(n: AccessibilityNodeInfo?, action: Int): AccessibilityNodeInfo? {
        if (n == null) return null
        if (n.contentDescription?.toString() == "Restoration Engine" && n.actionList.any { it.id == action }) return n
        for (i in 0 until n.childCount) find(n.getChild(i), action)?.let { return it }
        return null
    }

    private fun sync(block: () -> Unit) {
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        main.post { try { block() } catch (t: Throwable) { failure = t } finally { done.countDown() } }
        done.await(10, TimeUnit.SECONDS)
        failure?.let { throw it }
    }
}
