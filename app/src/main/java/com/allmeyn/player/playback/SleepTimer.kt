package com.allmeyn.player.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A running sleep timer: at [endAt] ([SleepTimer.clock]'s milliseconds), or null = when the song ends. */
data class Sleep(val endAt: Long?)

/**
 * Pauses the music after a while, or at the end of the song. Not saved: closing the app ends it.
 * The players watch [state] and do the pausing. Pure Kotlin, shared with the Windows app.
 */
object SleepTimer {
    /** The choices offered, in minutes. */
    val MINUTES = listOf(15, 30, 45, 60, 90)
    /** The music fades out over this long before the timer ends (Android's own output). */
    const val FADE_MS = 10_000L
    /** Ended this long ago, unnoticed (the device slept with the music paused): over, and nothing to pause. */
    private const val STALE_MS = 5_000L

    /** Milliseconds that only go forward, also while the device sleeps (Android sets elapsedRealtime). */
    @Volatile var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    private val _state = MutableStateFlow<Sleep?>(null)
    val state: StateFlow<Sleep?> = _state.asStateFlow()

    fun start(minutes: Int) { _state.value = Sleep(clock() + minutes * 60_000L) }
    fun atSongEnd() { _state.value = Sleep(null) }
    fun cancel() { _state.value = null }

    fun remainingMs(s: Sleep): Long? = s.endAt?.let { it - clock() }

    /** What the player should do now. */
    enum class Step { WAIT, FADE, PAUSE, OVER }

    fun step(remainingMs: Long): Step = when {
        remainingMs > FADE_MS -> Step.WAIT
        remainingMs > 0 -> Step.FADE
        remainingMs > -STALE_MS -> Step.PAUSE
        else -> Step.OVER
    }

    /** "Sleep timer", "Sleep in 24:10", "Sleep after this song". */
    fun label(s: Sleep?): String = when {
        s == null -> "Sleep timer"
        s.endAt == null -> "Sleep after this song"
        else -> {
            val sec = ((remainingMs(s) ?: 0).coerceAtLeast(0) + 999) / 1000
            "Sleep in %d:%02d".format(sec / 60, sec % 60)
        }
    }
}
