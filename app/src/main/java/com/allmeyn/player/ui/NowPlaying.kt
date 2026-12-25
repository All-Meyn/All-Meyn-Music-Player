package com.allmeyn.player.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.allmeyn.player.playback.SongLyrics
import com.allmeyn.player.library.Lyrics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.wexpa.liquidglass.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.wexpa.liquidglass.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.allmeyn.player.usb.UsbAudioDriver
import kotlin.math.roundToInt

/** Full-screen player: cover, seek bar, transport, what's playing and where it's going. */
@Composable
fun NowPlaying(
    player: PlayerUi,
    sourceLabel: String,
    peak: Float,
    driver: UsbAudioDriver.State,
    driverRoute: String,
    gainLabel: String?,
    dspOn: Boolean,
    bluetoothLabel: String?,
    qualityLabel: String?,
    onDacVolume: (Int) -> Unit,
    restorationButton: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var lyrics by remember(player.currentUri) { mutableStateOf<Lyrics?>(null) }
    LaunchedEffect(player.currentUri) { lyrics = withContext(Dispatchers.IO) { SongLyrics.find(context, player.currentUri) } }
    // Kept from song to song: one without lyrics shows its cover meanwhile.
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    val details: @Composable () -> Unit = {
        NowPlayingDetails(player, sourceLabel, peak, driver, driverRoute, gainLabel, dspOn, bluetoothLabel, qualityLabel, onDacVolume, restorationButton) {
            LyricsButton(lyrics, showLyrics) { showLyrics = it }
        }
    }
    val cover: @Composable (Modifier) -> Unit = { m ->
        val words = lyrics.takeIf { showLyrics }
        if (words != null) LyricsView(words, player.positionMs, player::seekTo, m) else Artwork(player.artPath, m, corner = 16.dp)
    }
    val wide = LocalWindowSize.current.wide
    BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = LocalBottomBarPadding.current)) {
        if (maxWidth > maxHeight && maxWidth >= 560.dp) {
            // Sideways phone or open Fold: the cover on the left, everything else beside it.
            val art = minOf(maxHeight - 24.dp, maxWidth * 0.45f)
            Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                cover(Modifier.size(art))
                Box(Modifier.weight(1f).fillMaxHeight().padding(start = 24.dp), contentAlignment = Alignment.Center) {
                    Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) { details() }
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                cover(Modifier.widthIn(max = if (wide) 480.dp else 380.dp).fillMaxWidth().aspectRatio(1f))
                Spacer(Modifier.height(20.dp))
                Column(Modifier.widthIn(max = 560.dp)) { details() }
            }
        }
    }
}

/** Title, seek bar, transport, source/output lines and the DAC volume. */
@Composable
private fun NowPlayingDetails(
    player: PlayerUi,
    sourceLabel: String,
    peak: Float,
    driver: UsbAudioDriver.State,
    driverRoute: String,
    gainLabel: String?,
    dspOn: Boolean,
    bluetoothLabel: String?,
    qualityLabel: String?,
    onDacVolume: (Int) -> Unit,
    restorationButton: @Composable () -> Unit,
    lyricsButton: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            player.title.ifBlank { "Nothing playing" }, style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(
            listOf(player.artist, player.album).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 2,
        )

        Spacer(Modifier.height(16.dp))
        // Seek: preview while dragging, seek on release.
        var dragging by remember { mutableStateOf<Float?>(null) }
        val duration = player.durationMs.coerceAtLeast(1)
        TrialSlider(
            value = dragging ?: (player.positionMs.toFloat() / duration).coerceIn(0f, 1f),
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { player.seekTo((it * duration).toLong()) }
                dragging = null
            },
            enabled = player.hasMedia && player.durationMs > 0,
        )
        Row(Modifier.fillMaxWidth()) {
            val shown = dragging?.let { (it * duration).toLong() } ?: player.positionMs
            Text(formatTime(shown), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text(formatTime(player.durationMs), style = MaterialTheme.typography.bodySmall)
        }

        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val on = MaterialTheme.colorScheme.primary
            val off = MaterialTheme.colorScheme.onSurfaceVariant
            restorationButton()
            IconButton(onClick = { player.toggleShuffle() }) {
                Icon(PlayerIcons.Shuffle, "Shuffle", tint = if (player.shuffle) on else off)
            }
            IconButton(onClick = { player.previous() }) { Icon(PlayerIcons.Previous, "Previous", Modifier.size(36.dp)) }
            FilledIconButton(onClick = { player.togglePlay() }, modifier = Modifier.size(72.dp), glass = AppGlass.prominent()) {
                Icon(if (player.isPlaying) PlayerIcons.Pause else PlayerIcons.Play, "Play/pause", Modifier.size(40.dp))
            }
            IconButton(onClick = { player.next() }) { Icon(PlayerIcons.Next, "Next", Modifier.size(36.dp)) }
            IconButton(onClick = { player.cycleRepeat() }) {
                Icon(
                    if (player.repeatMode == Player.REPEAT_MODE_ONE) PlayerIcons.RepeatOne else PlayerIcons.Repeat, "Repeat",
                    tint = if (player.repeatMode == Player.REPEAT_MODE_OFF) off else on,
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            FavoriteButton(player.currentUri)
            SleepTimerButton()
            lyricsButton()
        }

        // Where the sound comes from and where it goes.
        Spacer(Modifier.height(8.dp))
        InfoLine("Source", sourceLabel)
        qualityLabel?.let { InfoLine("Quality", it) }  // what the file really holds (song analysis)
        InfoLine(
            "Output",
            if (driver.active) "${driver.deviceName ?: "USB DAC"} · All-Meyn USB driver · " +
                (if (dspOn) "DSP on" else "bit-perfect") + " · ${driverRoute.removePrefix("USB driver · ")}"
            else bluetoothLabel ?: "Android audio",
        )
        if (!driver.active && gainLabel != null) InfoLine("Gain", "ReplayGain $gainLabel")
        if (!sourceLabel.contains("DoP")) {
            LinearProgressIndicator(progress = { peak }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        }

        driver.volume?.let { v ->
            Spacer(Modifier.height(12.dp))
            var vol by remember { mutableStateOf<Float?>(null) }
            Text(
                if (v.muted || v.step == 0) "DAC volume · muted" else "DAC volume · %.1f dB".format(v.db),
                style = MaterialTheme.typography.labelMedium,
            )
            Slider(
                value = vol ?: v.step.toFloat(),
                onValueChange = { vol = it },
                onValueChangeFinished = { vol?.let { onDacVolume(it.roundToInt()) }; vol = null },
                valueRange = 0f..v.maxStep.toFloat(),
            )
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    if (value.isBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.widthIn(min = 64.dp))
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
