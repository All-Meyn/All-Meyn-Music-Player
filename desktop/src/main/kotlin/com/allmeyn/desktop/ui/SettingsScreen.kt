package com.allmeyn.desktop.ui

import java.io.File
import java.awt.Frame
import java.awt.FileDialog
import com.allmeyn.player.dsp.DSD_PCM_CUTOFFS
import com.allmeyn.desktop.engine.DsdPcmSetting
import com.allmeyn.player.ui.GlassFrostSetting
import com.allmeyn.player.ui.OpenSourceLicencesDialog
import com.allmeyn.player.ui.OpenSourceNotices
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.allmeyn.desktop.engine.NativeEngine
import com.allmeyn.desktop.engine.OutputDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import com.allmeyn.player.ui.glass.Button
import com.allmeyn.player.ui.glass.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.foundation.clickable
import androidx.compose.material3.RadioButton
import com.allmeyn.player.ui.glass.Slider
import com.allmeyn.player.ui.glass.Switch
import com.allmeyn.player.ui.glass.LocalPanelTint
import androidx.compose.runtime.CompositionLocalProvider
import com.allmeyn.desktop.engine.OutputSettings
import com.allmeyn.desktop.engine.ReplayGainMode
import com.allmeyn.desktop.library.DesktopLibrary

/** Music folders, playback, appearance and the keyboard (the outputs are on the DAC screen). */
/**
 * Settings export / import (SettingsBackup, the same file as Android's): to move the sound settings,
 * saved EQs, the EQ per output and the playlists between the apps, or keep as a backup.
 */
@Composable
private fun BackupPanel(export: () -> String, import: (String) -> String) {
    var note by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Text(
        "Export saves the Restoration Engine and EQ settings, your saved EQs, what each output remembers, your playlists, favorites and play history, and settings saved for songs, in one file, " +
            "to import in the Android app or on another PC. Songs are found by title, artist and album. " +
            "Impulse-response WAVs aren't included.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = {
            val d = FileDialog(null as Frame?, "Export settings", FileDialog.SAVE).apply { file = "All-Meyn settings.txt"; isVisible = true }
            val f = d.file?.let { File(d.directory, it) } ?: return@OutlinedButton
            val text = export()
            scope.launch {
                note = withContext(Dispatchers.IO) {
                    runCatching { f.writeText(text); "Saved ${f.name}. Import it in the Android app (Settings → Backup)." }.getOrElse { "Couldn't save: ${it.message}" }
                }
            }
        }) { Text("Export settings") }
        OutlinedButton(onClick = {
            val d = FileDialog(null as Frame?, "Import settings", FileDialog.LOAD).apply { isVisible = true }
            val f = d.file?.let { File(d.directory, it) } ?: return@OutlinedButton
            scope.launch {
                val text = withContext(Dispatchers.IO) { runCatching { f.takeIf { it.length() <= 8_000_000 }?.readText() }.getOrNull() }
                note = if (text == null) "Couldn't read that file." else import(text)
            }
        }) { Text("Import settings") }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
}

/** DSD played as PCM: its low-pass and the +6 dB to PCM's level (as on Android). */
@Composable
private fun DsdPcmSettingView(onChange: () -> Unit) {
    var cutoff by remember { mutableStateOf(DsdPcmSetting.cutoffHz) }
    var gain by remember { mutableStateOf(DsdPcmSetting.gain) }
    Text("DSD as PCM", fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
    Text(
        "When DSD can't go to the DAC as DSD (shared mode, a DAC without DSD, or the Restoration Engine or an EQ on), " +
            "it's converted to PCM. The filter removes DSD's ultrasonic noise: 40 kHz keeps the most, 30 and 24 kHz remove " +
            "more (all flat to 20 kHz). DSD is mastered about 6 dB quieter than PCM: +6 dB brings it level, less for a song " +
            "whose peaks would clip (once it's analysed).",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        DSD_PCM_CUTOFFS.forEach { hz ->
            Row(Modifier.clickable { cutoff = hz; DsdPcmSetting.setCutoffHz(hz); onChange() }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = cutoff == hz, onClick = { cutoff = hz; DsdPcmSetting.setCutoffHz(hz); onChange() })
                Text("${hz / 1000} kHz")
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("+6 dB to PCM level", Modifier.weight(1f))
        Switch(checked = gain, onCheckedChange = { v -> gain = v; DsdPcmSetting.setGain(v); onChange() })
    }
}

@Composable
fun SettingsScreen(
    library: DesktopLibrary,
    output: OutputSettings,
    replayGain: ReplayGainMode,
    onDsdPcmChange: () -> Unit,
    onExportSettings: () -> String,
    onImportSettings: (String) -> String,
    backdrop: Int,
    onBackdropChange: (Int) -> Unit,
    glassFrost: Int,
    onGlassFrostChange: (Int) -> Unit,
    mediaKeys: Boolean,
    mediaKeysTaken: Int?,
    onMediaKeysChange: (Boolean) -> Unit,
    onReplayGainChange: (ReplayGainMode) -> Unit,
    onAddFolder: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    onRescan: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp).padding(bottom = PLAYER_BAR_SPACE),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            ScreenTitle("Settings")
            Panel("Music folders") {
                if (library.folders.isEmpty()) Text("No folders yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                library.folders.forEach { folder ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(folder, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onRemoveFolder(folder) }, enabled = library.scanProgress == null) { Text("Remove") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onAddFolder, enabled = library.scanProgress == null) { Text("Add folder…") }
                    OutlinedButton(onClick = onRescan, enabled = library.scanProgress == null && library.folders.isNotEmpty()) { Text("Rescan") }
                    val p = library.scanProgress
                    Text(
                        if (p != null) "Reading ${p.first} / ${p.second}…" else "${library.view.tracks.size} songs, ${library.view.albums.size} albums",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Panel("Appearance") {
                Row {
                    Text("Background art", Modifier.weight(1f))
                    Text(if (backdrop == 0) "Off" else "$backdrop %", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Slider(
                    value = backdrop.toFloat(), valueRange = 0f..100f,
                    onValueChange = { onBackdropChange((Math.round(it / 5f) * 5).coerceIn(0, 100)) },
                )
                Text(
                    "How much of the playing song's cover shows behind the app (blurred, turning slowly while music plays).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                GlassFrostSetting(glassFrost, onGlassFrostChange)
            }
            Panel("Backup") { BackupPanel(onExportSettings, onImportSettings) }
            Panel("Keyboard") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Media keys", fontWeight = FontWeight.Medium)
                        Text(
                            when {
                                !mediaKeys -> "Off: the keyboard's play/pause, next and previous keys go to other apps."
                                mediaKeysTaken == null -> "Starting…"
                                mediaKeysTaken == 0b1111 -> "Play/pause, next, previous and stop control All-Meyn, also in the background."
                                mediaKeysTaken == 0 -> "Another app is using the media keys; close it and turn this off and on."
                                else -> "Some media keys are used by another app; the rest control All-Meyn."
                            },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = mediaKeys, onCheckedChange = onMediaKeysChange)
                }
                Spacer(Modifier.height(4.dp))
                Text("Shortcuts", fontWeight = FontWeight.Medium)
                ShortcutAction.entries.forEach { a ->
                    Row {
                        Text(a.keys, Modifier.width(110.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        Text(a.label, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Panel("Playback") {
                Text("ReplayGain", fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    ReplayGainMode.entries.forEach { mode ->
                        Row(Modifier.clickable { onReplayGainChange(mode) }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = replayGain == mode, onClick = { onReplayGainChange(mode) })
                            Text(mode.label)
                        }
                    }
                }
                Text(
                    if (ReplayGainMode.appliesTo(output)) "Evens out loudness between songs from their ReplayGain tags. Only lowers volume, never boosts."
                    else "Bit-perfect output (exclusive mode or ASIO) plays files untouched, so ReplayGain is off there. It applies with exclusive mode off.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DsdPcmSettingView(onDsdPcmChange)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(BrandMark.vector, contentDescription = null, tint = BrandCopper, modifier = Modifier.size(width = 46.dp, height = 24.dp))
                Text("All-Meyn Player $appVersion · Your library. Your hardware. All yours.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("ASIO is a trademark and software of Steinberg Media Technologies GmbH.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            var licences by remember { mutableStateOf(false) }
            TextButton(onClick = { licences = true }) { Text("Open-source licences") }
            if (licences) {
                val text = remember { OpenSourceNotices::class.java.getResourceAsStream("/${OpenSourceNotices.LICENCE_FILE}")?.bufferedReader()?.use { it.readText() } }
                OpenSourceLicencesDialog(text, OpenSourceNotices.windows) { licences = false }
            }
        }
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    val fill = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f)
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        // Translucent, not glass (as Android's PanelCard): the background art shows through.
        colors = CardDefaults.cardColors(
            containerColor = fill,
            contentColor = MaterialTheme.colorScheme.onSurface,  // (not derivable from a translucent colour)
        ),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            CompositionLocalProvider(LocalPanelTint provides fill) { content() }
        }
    }
}

/** The DAC: which output plays, how songs reach it (exclusive, DoP, ASIO and its panels), and the engine. */
@Composable
fun DacScreen(output: OutputSettings, onOutputChange: (OutputSettings) -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp).padding(bottom = PLAYER_BAR_SPACE),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            ScreenTitle("DAC")
            OutputCard(output, onOutputChange)
            EngineCard()
            Text("ASIO is a trademark and software of Steinberg Media Technologies GmbH.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun EngineCard() {
    Panel("Audio engine") {
        when (val s = NativeEngine.status) {
            is NativeEngine.Status.Ready -> {
                Line("Decoder", "FFmpeg ${s.ffmpeg}")
                Line("Formats", s.formats.joinToString(", "))
                Line("DSD", "Native with ASIO (when the driver does DSD), else DoP (exclusive or ASIO), else PCM")
            }
            is NativeEngine.Status.Unavailable -> Text(
                "The audio engine didn't load: ${s.reason}",
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Pick the output and how songs reach it. */
@Composable
private fun OutputCard(settings: OutputSettings, onChange: (OutputSettings) -> Unit) {
    var devices by remember { mutableStateOf<List<OutputDevice>?>(null) }
    var asio by remember { mutableStateOf<List<String>>(emptyList()) }
    var panelErrors by remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            devices = NativeEngine.devices()
            asio = NativeEngine.asioDriverNames()
        }
    }
    Panel("Output") {
        val list = devices
        val choices = listOf<OutputDevice?>(null) + list.orEmpty()
        choices.forEachIndexed { i, d ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val id = d?.id.orEmpty()
            Row(
                Modifier.fillMaxWidth().clickable { onChange(settings.copy(deviceId = id)) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = settings.deviceId == id, onClick = { onChange(settings.copy(deviceId = id)) })
                Column(Modifier.padding(start = 8.dp)) {
                    if (d == null) {
                        Text("Windows default", fontWeight = FontWeight.Medium)
                        Text(list?.firstOrNull { it.isDefault }?.name ?: "Follows Windows' sound settings", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Text(d.name, fontWeight = FontWeight.Medium)
                        Text("Windows mixer: ${d.mixLabel}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (list == null) Text("Looking for outputs…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (asio.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("ASIO drivers", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            asio.forEachIndexed { i, name ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val id = OutputSettings.asioId(name)
                Row(
                    Modifier.fillMaxWidth().clickable { onChange(settings.copy(deviceId = id)) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = settings.deviceId == id, onClick = { onChange(settings.copy(deviceId = id)) })
                    Column(Modifier.padding(start = 8.dp).weight(1f)) {
                        Text(name, fontWeight = FontWeight.Medium)
                        Text("ASIO · bit-perfect · native DSD when the driver supports it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        panelErrors[name]?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    }
                    // Each driver's own settings (buffer size, the DAC's options), whether or not it's selected.
                    TextButton(onClick = {
                        scope.launch { panelErrors = panelErrors + (name to withContext(Dispatchers.IO) { NativeEngine.asioControlPanel(name) }) }
                    }) { Text("Control panel") }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // ASIO always has the DAC to itself; exclusive is a WASAPI choice.
        if (!settings.isAsio) SwitchLine(
            "Exclusive mode (bit-perfect)",
            "Each song goes to the DAC at its own rate and bit depth, untouched, bypassing the Windows mixer. " +
                "Other apps can't play on this output meanwhile; use the DAC's volume.",
            settings.exclusive,
        ) { onChange(settings.copy(exclusive = it)) }
        SwitchLine(
            "DSD as DoP",
            when {
                settings.isAsio -> "Native DSD comes first; DoP is used when the driver doesn't take DSD. Off: PCM instead."
                settings.exclusive -> "DSF/DFF reach the DAC as DSD (packed in PCM frames). Off: DSD plays as PCM."
                else -> "Needs exclusive mode; DSD plays as PCM meanwhile."
            },
            settings.dop, enabled = settings.dopPossible,
        ) { onChange(settings.copy(dop = it)) }
    }
}

@Composable
private fun SwitchLine(title: String, detail: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked && enabled, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row {
        Text(label, Modifier.width(120.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}

/** The installed version (jpackage sets it for the packaged app; "dev" when run from Gradle). */
private val appVersion: String = System.getProperty("jpackage.app-version") ?: "dev"
