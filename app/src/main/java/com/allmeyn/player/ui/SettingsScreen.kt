package com.allmeyn.player.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import com.allmeyn.player.library.SettingsTransfer
import com.allmeyn.player.AllMeynApp
import com.allmeyn.player.dsp.DSD_PCM_CUTOFFS
import com.allmeyn.player.decode.DsdPcm
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.size
import com.allmeyn.player.R
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.vector.ImageVector
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import com.wexpa.liquidglass.material3.Button
import com.wexpa.liquidglass.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.wexpa.liquidglass.material3.OutlinedButton
import com.wexpa.liquidglass.material3.Slider
import com.wexpa.liquidglass.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.allmeyn.player.BuildConfig
import com.allmeyn.player.library.MusicLibrary
import com.allmeyn.player.usb.DacStatus
import com.allmeyn.player.playback.ReplayGain
import com.allmeyn.player.usb.UsbAudioDriver
import kotlin.math.roundToInt

/**
 * Settings export / import: one text file (SettingsBackup) to move the sound settings, saved EQs,
 * the EQ per output and the playlists to the Windows app or another phone, or keep as a backup.
 */
@UnstableApi
@Composable
private fun BackupSection() {
    val context = LocalContext.current
    val app = context.applicationContext as AllMeynApp
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            note = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(SettingsTransfer.export(app).toByteArray()) }
                    "Saved. Import it in the Windows app or on another phone (Settings → Backup)."
                }.getOrElse { "Couldn't save: ${it.message}" }
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().takeIf { b -> b.size <= 8_000_000 }?.decodeToString() } }.getOrNull()
            }
            note = if (text == null) "Couldn't read that file." else withContext(Dispatchers.IO) { SettingsTransfer.import(app, text) }
        }
    }
    Text(
        "Export saves the Restoration Engine and EQ settings, your saved EQs, what each output remembers, your playlists, favorites and play history, and settings saved for songs, in one file, " +
            "to import in the Windows app or on another phone. Songs are found by title, artist and album. " +
            "Impulse-response WAVs aren't included.",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { save.launch("All-Meyn settings.txt") }, glass = AppGlass.regular) { Text("Export settings") }
        OutlinedButton(onClick = { open.launch(arrayOf("text/*", "application/octet-stream")) }, glass = AppGlass.regular) { Text("Import settings") }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
}

/**
 * DSD played as PCM: its low-pass (40 kHz at 176.4 kHz, or 30 / 24 kHz at 88.2 kHz) and the +6 dB
 * to PCM's level (per song, as far as its peaks allow). Saved in DsdPcm; a DSD song re-opens.
 */
@Composable
private fun DsdPcmSetting() {
    val context = LocalContext.current
    var cutoff by remember { mutableStateOf(DsdPcm.cutoffHz(context)) }
    var gain by remember { mutableStateOf(DsdPcm.gain(context)) }
    Text("DSD as PCM", fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
    Text(
        "When DSD can't go to the DAC as DSD (no DSD DAC, the phone's own output, or the Restoration Engine or an EQ on), " +
            "it's converted to PCM. The filter removes DSD's ultrasonic noise: 40 kHz keeps the most, 30 and 24 kHz remove " +
            "more (all flat to 20 kHz). DSD is mastered about 6 dB quieter than PCM: +6 dB brings it level, less for a song " +
            "whose peaks would clip (once it's analysed).",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DSD_PCM_CUTOFFS.forEach { hz ->
            FilterChip(
                selected = cutoff == hz,
                onClick = { cutoff = hz; DsdPcm.setCutoffHz(context, hz) },
                glass = if (cutoff == hz) AppGlass.prominent() else AppGlass.regular,
                label = { Text("${hz / 1000} kHz") },
            )
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("+6 dB to PCM level", Modifier.weight(1f))
        Switch(checked = gain, onCheckedChange = { v -> gain = v; DsdPcm.setGain(context, v) })
    }
}

/** Music folders, links to the sound screens, playback, appearance and the plugin tap. */
@UnstableApi
@Composable
fun SettingsScreen(
    library: MusicLibrary.State,
    folderLabel: (Uri) -> String,
    onAddFolder: () -> Unit,
    onRemoveFolder: (Uri) -> Unit,
    onRescan: () -> Unit,
    replayGain: ReplayGain.Mode,
    onReplayGain: (ReplayGain.Mode) -> Unit,
    backdropStrength: Int,
    onBackdropStrength: (Int) -> Unit,
    glassFrost: Int,
    onGlassFrost: (Int) -> Unit,
    libraryLeft: Boolean,
    onLibraryLeft: (Boolean) -> Unit,
    restorationDetail: String,
    eqOn: Boolean,
    dacLabel: String,
    onOpenDsp: () -> Unit,
    onOpenEq: () -> Unit,
    onOpenDac: () -> Unit,
    pluginName: String,
    pluginFormat: String,
    decoderLabel: String?,
    peak: Float,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = LocalBottomBarPadding.current).padding(horizontal = sideInset()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ---- Library
        Section("Music folders") {
            if (library.folders.isEmpty()) Text("No folders yet.", style = MaterialTheme.typography.bodySmall)
            library.folders.forEach { uri ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(folderLabel(uri), Modifier.weight(1f))
                    IconButton(onClick = { onRemoveFolder(uri) }) { Icon(Icons.Filled.Delete, "Remove folder") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onAddFolder, glass = AppGlass.prominent()) { Text("Add folder") }
                OutlinedButton(onClick = onRescan, enabled = !library.scanning && library.folders.isNotEmpty(), glass = AppGlass.regular) { Text("Rescan") }
            }
            Text(
                if (library.scanning) library.progress else "${countOf(library.tracks.size, "song")} · ${countOf(library.albums.size, "album")}",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // ---- Sound (each opens its own screen)
        Section("Sound") {
            OpenRow("Restoration Engine", restorationDetail, onOpenDsp)
            OpenRow("Headphone EQ", if (eqOn) "On" else "Off", onOpenEq)
            OpenRow("DAC", dacLabel, onOpenDac)
        }
        Section("Playback") {
            Text("ReplayGain", fontWeight = FontWeight.Medium)
            Text(
                "Evens out loudness between songs using their ReplayGain tags (only turns down). " +
                    "Applies to Android output only: the bit-perfect USB driver never changes the audio.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReplayGain.Mode.entries.forEach { m ->
                    FilterChip(
                        selected = replayGain == m,
                        onClick = { onReplayGain(m) },
                        glass = if (replayGain == m) AppGlass.prominent() else AppGlass.regular,
                        label = { Text(m.name.lowercase().replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
            DsdPcmSetting()
        }
        Section("Backup") { BackupSection() }
        Section("Appearance") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Background art", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                Text(if (backdropStrength == 0) "Off" else "$backdropStrength %", color = MaterialTheme.colorScheme.primary)
            }
            Text(
                "How strongly the playing song's blurred cover shows behind the app. 0 % = plain background.",
                style = MaterialTheme.typography.bodySmall,
            )
            // Live while dragging; saved only when the 5 % step changes.
            Slider(
                value = backdropStrength.toFloat(),
                onValueChange = { v -> (v / 5f).roundToInt().times(5).let { if (it != backdropStrength) onBackdropStrength(it) } },
                valueRange = 0f..100f,
                steps = 19,
            )
            GlassFrostSetting(glassFrost, onGlassFrost)
            GlassTrialSetting()
            Text("Library side", fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
            Text(
                "On an open Fold or a tablet, Now playing takes 60 % of the screen while music plays and " +
                    "the library 40 %. Pick the side for the library: right for right hand, left for left hand.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(true to "Left", false to "Right").forEach { (left, label) ->
                    FilterChip(
                        selected = libraryLeft == left,
                        onClick = { onLibraryLeft(left) },
                        glass = if (libraryLeft == left) AppGlass.prominent() else AppGlass.regular,
                        label = { Text(label) },
                    )
                }
            }
        }

        // ---- Plugin
        Section("Plugin capture · $pluginName") {
            Text(pluginFormat, style = MaterialTheme.typography.bodySmall)
            decoderLabel?.let { Text("Decoder: $it", style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(progress = { peak }, modifier = Modifier.fillMaxWidth())
        }

        Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(ImageVector.vectorResource(R.drawable.ic_brand_mark), null, Modifier.size(48.dp), tint = BrandCopper)
            Text("All-Meyn Player ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelMedium)
            Text(stringResource(R.string.tagline), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LicencesButton()
        }
    }
}

/** "Open-source licences": the credits and the GPL-3.0 text bundled as an asset. */
@Composable
private fun LicencesButton() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("Open-source licences") }
    if (open) {
        val text = remember { runCatching { context.assets.open(OpenSourceNotices.LICENCE_FILE).bufferedReader().use { it.readText() } }.getOrNull() }
        OpenSourceLicencesDialog(text, OpenSourceNotices.android) { open = false }
    }
}

/** The DAC: what plays where, the bit-perfect USB driver, DSD, the DAC's volume, and USB diagnostics. */
@UnstableApi
@Composable
fun DacScreen(
    driver: UsbAudioDriver.State,
    driverStatus: String,
    androidDac: DacStatus,
    onDriver: (Boolean) -> Unit,
    onDacVolume: (Int) -> Unit,
    onNativeDsd: (Boolean) -> Unit,
    onAutoForDsd: (Boolean) -> Unit,
    onProbe: ((String) -> Unit) -> Unit,
    onTone: (Int, Int) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = LocalBottomBarPadding.current).padding(horizontal = sideInset()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Section("Output") {
            if (driver.active) {
                Text("${driver.deviceName ?: "USB DAC"} · All-Meyn USB driver", fontWeight = FontWeight.Medium)
                Text(driverStatus.substringBefore('\n'), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(androidDac.deviceName ?: "Phone output", fontWeight = FontWeight.Medium)
                Text(androidDac.detail, style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Bit-perfect USB driver", fontWeight = FontWeight.Medium)
                    Text(
                        "Bypasses Android's mixer. Stays on and comes back when the DAC is plugged in.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = driver.active, enabled = !driver.busy, onCheckedChange = onDriver)
            }
            if (driver.message.isNotEmpty()) Text(driver.message, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Native DSD", fontWeight = FontWeight.Medium)
                    Text(
                        "Sends DSD in the DAC's own DSD mode (up to DSD512). Off: DoP (up to DSD256) for DACs that misbehave.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = driver.nativeDsd, onCheckedChange = onNativeDsd)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Turn on for DSD", fontWeight = FontWeight.Medium)
                    Text(
                        "Switches the USB driver on by itself when a DSD song starts, so it plays as DSD instead of PCM. Other apps can't use the DAC while the driver is on.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = driver.autoForDsd, onCheckedChange = onAutoForDsd)
            }
            driver.volume?.let { v ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (v.muted || v.step == 0) "DAC volume · muted" else "DAC volume · %.1f dB".format(v.db),
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(140.dp),
                    )
                    // Commit on release: each change is a USB control request.
                    var dragging by remember { mutableStateOf<Float?>(null) }
                    Slider(
                        value = dragging ?: v.step.toFloat(),
                        onValueChange = { dragging = it },
                        onValueChangeFinished = { dragging?.let { onDacVolume(it.roundToInt()) }; dragging = null },
                        valueRange = 0f..v.maxStep.toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Section("USB diagnostics") {
            var probe by rememberSaveable { mutableStateOf("") }
            if (driverStatus.isNotEmpty()) {
                Text(driverStatus, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { probe = "Probing…"; onProbe { probe = it } }, glass = AppGlass.regular) { Text("Probe DAC") }
                if (driver.active) {
                    OutlinedButton(onClick = { onTone(44100, 16) }, glass = AppGlass.regular) { Text("Tone 44.1/16") }
                    OutlinedButton(onClick = { onTone(96000, 32) }, glass = AppGlass.regular) { Text("96/32") }
                }
            }
            if (probe.isNotEmpty()) {
                SelectionContainer(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    Text(probe, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

/** A setting that opens its own screen: name, state, Open. */
@Composable
private fun OpenRow(title: String, detail: String, onOpen: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = onOpen, glass = AppGlass.regular) { Text("Open") }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    PanelCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}
