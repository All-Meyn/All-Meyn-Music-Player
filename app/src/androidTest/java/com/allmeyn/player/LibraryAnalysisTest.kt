package com.allmeyn.player

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.allmeyn.player.playback.LibraryAnalysis
import com.allmeyn.player.playback.LibraryAnalysisService
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The library's analysis goes on while plugged in, whatever the battery does, and stops when unplugged. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LibraryAnalysisTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as AllMeynApp

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    private fun waitFor(what: String, seconds: Int = 20, met: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + seconds * 1000
        while (!met()) {
            assertTrue(what, SystemClock.elapsedRealtime() < until)
            Thread.sleep(100)
        }
    }

    private fun looked() = LibraryAnalysis.progress?.first ?: 0

    @After fun restore() {
        LibraryAnalysis.testSongs = null
        shell("dumpsys battery unplug")
        waitFor("the service ends") { !LibraryAnalysisService.running }
        shell("dumpsys battery reset")
        shell("dumpsys deviceidle whitelist -${app.packageName}")
    }

    @Test fun goesOnWhenTheBatteryIsFull() {
        val clip = File(app.filesDir, "analysis.flac")
        instrumentation.context.assets.open("clip16.flac").use { from -> clip.outputStream().use { from.copyTo(it) } }
        // The same file under many names: songs enough to outlast the test.
        LibraryAnalysis.testSongs = List(20_000) { "file://${clip.path}?$it" }
        // As after "Keep going when the battery is full".
        shell("dumpsys deviceidle whitelist +${app.packageName}")
        // Plugged in, held at 80 %: Android's "not charging".
        shell("dumpsys battery set ac 1")
        shell("dumpsys battery set status 4")
        shell("dumpsys battery set level 80")
        LibraryAnalysis.check(app)
        waitFor("the service starts") { LibraryAnalysisService.running }
        waitFor("songs are analysed") { looked() > 2 }
        // It drops a little, which ends Android's "charging" and with it the job.
        shell("dumpsys battery set level 79")
        Thread.sleep(2_000)
        val before = looked()
        waitFor("it goes on at 79 %, plugged in") { looked() > before + 2 }
        assertTrue(LibraryAnalysisService.running)
        shell("dumpsys battery unplug")
        waitFor("it stops when unplugged") { !LibraryAnalysisService.running }
        val after = looked()
        Thread.sleep(1_500)
        assertTrue("nothing runs on the battery", looked() == after)
        LibraryAnalysis.check(app)
        Thread.sleep(1_000)
        assertFalse("nor starts on it", LibraryAnalysisService.running)
    }
}
