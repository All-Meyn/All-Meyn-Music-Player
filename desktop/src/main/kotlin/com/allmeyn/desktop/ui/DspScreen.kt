package com.allmeyn.desktop.ui

import com.allmeyn.player.ui.lowVolumeLine
import com.allmeyn.player.ui.LOW_VOLUME_NOTE
import com.allmeyn.player.ui.LOW_VOLUME_LABEL
import com.allmeyn.player.ui.BOOST_LABEL
import com.allmeyn.player.ui.BoostSettings
import com.allmeyn.player.ui.OutputEngineCard
import com.allmeyn.player.ui.OutputEngineUi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.allmeyn.player.ui.glass.OutlinedButton
import com.allmeyn.player.ui.glass.Slider
import com.allmeyn.player.ui.glass.FilterChip
import com.allmeyn.player.ui.glass.Switch
import com.allmeyn.player.ui.glass.LocalPanelTint
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.allmeyn.player.ui.SongSettingsCard
import com.allmeyn.player.ui.SongSettingsUi
import com.allmeyn.player.dsp.compareLabel
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.allmeyn.desktop.engine.DspStore
import com.allmeyn.desktop.library.DesktopEqProfiles
import com.allmeyn.player.dsp.ConvKind
import com.allmeyn.player.dsp.ConvolutionFiles
import com.allmeyn.player.dsp.ConvolutionFilter
import com.allmeyn.player.dsp.EqProfile
import com.allmeyn.player.dsp.GraphicEqParser
import com.allmeyn.player.dsp.OpraPresets
import com.allmeyn.player.dsp.OutputEqStore
import com.allmeyn.player.dsp.OutputId
import com.allmeyn.player.ui.OutputEqSection
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.allmeyn.player.dsp.WavReader
import com.allmeyn.player.dsp.importEqFile
import com.allmeyn.player.ui.ConvolutionEqEditor
import com.allmeyn.player.ui.HeadphoneEqEditor
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import com.allmeyn.player.dsp.DspMeters
import com.allmeyn.player.dsp.CROSSFEED_LEVELS
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.DspProcessor
import com.allmeyn.desktop.engine.SongScan
import com.allmeyn.player.dsp.AutoProfile
import com.allmeyn.player.dsp.DECLIPPER_LABEL
import com.allmeyn.player.dsp.DEEP_BASS_LABEL
import com.allmeyn.player.dsp.deepBassLine
import com.allmeyn.player.dsp.HARSHNESS_LABEL
import com.allmeyn.player.dsp.harshnessLine
import com.allmeyn.player.dsp.restoreLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.roundToInt

private val BAND_NAMES = listOf("LF", "LMF", "HMF", "HF")

/** OPRA's logo for its attribution (tinted to the theme where it's drawn). */
private val opraLogo: ImageBitmap? by lazy {
    runCatching {
        OpraPresets::class.java.getResourceAsStream("/opra_logo.png")?.use { org.jetbrains.skia.Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap() }
    }.getOrNull()
}

/**
 * The Restoration Engine, as on Android: its switch, processor order (Vocal & Detail Restoration
 * pinned first; the others drag), each processor's settings and meters, Volume / Soft Clip. Changes
 * apply at once and are saved.
 */
@Composable
fun DspScreen(
    params: DspParams,
    /** Settings of its own for the song playing (given what it plays with now); null = nothing playing. */
    songSettings: (@Composable (asHeard: DspParams) -> SongSettingsUi)? = null,
    perOutput: OutputEngineUi? = null,
    onChange: ((DspParams) -> DspParams) -> Unit,
) {
    ReleaseAbOnLeave(onChange)
    var meters by remember { mutableStateOf<DspMeters?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            meters = withContext(Dispatchers.IO) { DspStore.meters() }
            delay(66)
        }
    }
    val p = params
    // Under auto settings per song the sliders sit at this song's own values (worked out here from its
    // measured effects, so they follow a drag at once), and dragging one shifts every song (AutoProfile).
    val effects = meters?.songEffects?.takeIf { p.enabled && p.autoPerSong }
    val song = effects?.let { AutoProfile.apply(p, it) } ?: p
    val autoBass = AutoProfile.decidesBass(effects)  // auto switches Bass Restoration, not its switch
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp).padding(bottom = PLAYER_BAR_SPACE),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ScreenTitle("Restoration Engine")
            Section("Restoration Engine", on = p.enabled, toggle = { v -> onChange { it.copy(enabled = v) } }) {
                Note(
                    "Restores what mastering and encoding took out: vocal detail, dynamics, bass and impact. " +
                        "Processes the music, so it's no longer bit-perfect while on (also with exclusive mode or ASIO), " +
                        "and DSD plays as PCM. Off = untouched audio again. The Headphone EQ has its own switch.",
                )
                val amount = meters?.restoreAmount
                if (p.compare && p.processes) {
                    Text(compareLabel(meters?.compareDb ?: 0f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                } else if (p.delta && p.restorationActive) {
                    Text("Playing only what the engine adds to the music", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                } else if (p.enabled && amount != null) {
                    Text(restoreLabel(amount), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                if (p.processes) {
                    AbButton(p.compare, "A/B: hear the original", "A/B: back to the engine") { v -> onChange { it.copy(compare = v) } }
                }
                // Hear only the changes: what the engine adds (rebuilt peaks, sharpened attacks, Air), to
                // hear where it does too much.
                if (p.restorationActive) {
                    AbButton(p.delta, "Hear only the changes", "Back to the music") { v -> onChange { it.copy(delta = v) } }
                }
                if (p.processes) AbNote()
                if (perOutput != null) OutputEngineCard(perOutput)
                if (p.enabled && songSettings != null) SongSettingsCard(songSettings(song))
                if (p.enabled && !p.ownSettings) {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Auto settings per song", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                        Switch(checked = p.autoPerSong, onCheckedChange = { v -> onChange { it.copy(autoPerSong = v) } })
                    }
                    if (p.autoPerSong) {
                        // The dynamics rating: how squashed songs are judged to be (Standard | Gentle).
                        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Dynamics rating", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Standard", style = MaterialTheme.typography.bodyMedium,
                                color = if (p.gentleRating) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                            )
                            Switch(
                                checked = p.gentleRating, onCheckedChange = { v -> onChange { it.copy(gentleRating = v) } },
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                            Text(
                                "Gentle", style = MaterialTheme.typography.bodyMedium,
                                color = if (p.gentleRating) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        when {
                            !p.autoPerSong -> "Every song uses the settings below."
                            effects != null -> "This song: ${AutoProfile.label(song)}"
                            else -> "This song isn't analysed yet: it uses the settings below."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (p.autoPerSong) {
                        SongScan.progress?.let { (done, total) ->
                            Text(
                                if (done >= total) "Library: all $total songs analysed" else "Library: $done of $total songs analysed",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Text(
                            "Songs are analysed ahead of playback (and the whole library after each library scan). Each one starts " +
                                "from your settings, and its Dynamics, Impact, Bass, Presence and Air are corrected for what " +
                                "the engine measurably does to it: sharper cymbals, tone change, thinner bass, loudness range. Release follows its beat, and the Transitions keep its loudness and bass level. Gentle rates every " +
                                "song as less squashed, so it's restored less. Those sliders sit at this song's own values; " +
                                    "drag one and other songs move to match.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            Text("Chain", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Section(null) {
                // A fixed order: De-clipper, Vocal & Detail, Bass, Impact, Compressor / Expander, Deep Bass, Harshness Control.
                ChainRow(1, DECLIPPER_LABEL, null, p.declipOn, p.enabled, { v -> onChange { it.copy(declipOn = v) } })
                DspParams.CHAIN.forEachIndexed { i, proc ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    // (Bass Restoration: auto decides per song, so its switch only shows what this song gets.)
                    val auto = autoBass && proc == DspProcessor.BASS
                    ChainRow(i + 2, if (auto) proc.label + " (Auto)" else proc.label, null, isOn(if (auto) song else p, proc), p.enabled && !auto, { v -> onChange { setOn(it, proc, v) } })
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ChainRow(DspParams.CHAIN.size + 2, DEEP_BASS_LABEL, null, p.deepBassOn, p.enabled, { v -> onChange { it.copy(deepBassOn = v) } })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ChainRow(DspParams.CHAIN.size + 3, HARSHNESS_LABEL, null, p.harshOn, p.enabled, { v -> onChange { it.copy(harshOn = v) } })
            }

            Section("Pre-gain", on = p.enabled && p.preGainDb != 0f) {
                LabeledSlider("Pre-gain", "${signed(p.preGainDb)} dB", p.preGainDb, -12f..0f, 0.5f) { v -> onChange { it.copy(preGainDb = v) } }
                Note(
                    "Turns the music down before the chain, so Impact, Air, rebuilt peaks and boosts have room " +
                        "and the limiter has less to do. The default −8 dB leaves enough room that the limiter rarely has to act; see the usual advice for restoring " +
                        "clipped masters; turn Volume up if you want the level back.",
                )
            }

            Section(DECLIPPER_LABEL, on = p.enabled && (p.declipOn || p.declipAuto)) {
                Note(
                    "Rebuilds the tops of clipped peaks (flattened by loud mastering) from the frequencies of the " +
                        "music around them, before anything else processes it. Rebuilt peaks can go over 0 dBFS, so keep " +
                        "the limiter on. Works on hard clipping in lossless files; MP3/AAC smear the clipped tops, so it " +
                        "finds little there.",
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Auto: only songs found clipped", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Switch(checked = p.declipAuto, onCheckedChange = { v -> onChange { it.copy(declipAuto = v) } }, enabled = p.enabled && !p.declipOn)
                }
                Note(
                    "Auto: songs the background analysis found clipped are rebuilt, others pass through " +
                        "untouched. Songs are analysed ahead of playback (the next one in the queue).",
                )
                if (p.enabled && (p.declipOn || p.declipAuto) && meters != null) {
                    val rate = meters?.declipPerSecond ?: 0f
                    Text(
                        if (rate >= 0.5f) "Rebuilding about ${rate.roundToInt()} clipped peaks per second" else "No clipping found right now",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Section(DspProcessor.VOCAL.label, on = p.enabled && p.vocalOn) {
                LabeledSlider("Presence", "${song.presencePercent.roundToInt()} %", song.presencePercent, 0f..100f, 1f) { v -> onChange { AutoProfile.setPresence(it, v, effects) } }
                LabeledSlider("Detail", "${p.detailPercent.roundToInt()} %", p.detailPercent, 0f..100f, 1f) { v -> onChange { it.copy(detailPercent = v) } }
                LabeledSlider("Air", "${song.airPercent.roundToInt()} %", song.airPercent, 0f..100f, 1f) { v -> onChange { AutoProfile.setAir(it, v, effects) } }
                Note(
                    "Works on the centre of the mix, where vocals sit. Presence: crisper consonants and attacks. " +
                        "Detail: lifts quiet passages a little. Air: adds sparkle above 9 kHz, and on " +
                        "MP3/AAC fills in the treble the encoder cut off.",
                )
                GainMeter("Vocal", meters?.vocalDb ?: 0f, -20f, 6f)
                val cutoff = meters?.airCutoffHz
                if (p.enabled && p.vocalOn && cutoff != null) {
                    Text(
                        if (cutoff > 0f) "Air source: lossy, treble ends near ${"%.1f".format(cutoff / 1000f)} kHz (Air fills above it)"
                        else "Air source: full range",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            p.order.filter { it != DspProcessor.VOCAL }.forEach { proc ->
                when (proc) {
                    DspProcessor.COMPANDER -> Section(proc.label, on = p.enabled && p.companderOn) {
                        LabeledSlider(
                            "Dynamics", "${signed(song.expansionPercent)} % · ${song.ratioLabel}" +
                                if (song.expansionPercent < 0) " (compress)" else if (song.expansionPercent > 0) " (expand)" else "",
                            song.expansionPercent, -50f..50f, 1f,
                        ) { v -> onChange { AutoProfile.setDynamics(it, v, effects) } }
                        LabeledSlider("Transition", "${signed(song.transitionDb)} dB from the song", song.transitionDb, -12f..12f, 0.5f) { v -> onChange { AutoProfile.setTransition(it, v, effects) } }
                        LabeledSlider("HF Trim", "${signed(p.hfTransitionDb)} dB", p.hfTransitionDb, -10f..10f, 0.5f) { v -> onChange { it.copy(hfTransitionDb = v) } }
                        BandMeters(meters?.companderDb, -20f, 12f)
                    }
                    DspProcessor.BASS -> Section(proc.label, on = p.enabled && song.bassOn) {
                        LabeledSlider("Amount", song.bassLabel, song.bassPercent, 0f..100f, 1f) { v -> onChange { AutoProfile.setBass(it, v, effects) } }
                        if (autoBass) {
                            Text(
                                when {
                                    song.bassOn -> "Auto turned this on for this song. Set Amount to 0 to keep it off in every song."
                                    p.bassPercent <= 0f -> "Off in every song: raise Amount to let auto use it."
                                    else -> "Auto left this off: the song is already dynamic. Amount is your setting for other songs."
                                },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        LabeledSlider("Bass Transition", "${signed(song.bassTransitionDb)} dB from the song", song.bassTransitionDb, -12f..12f, 0.5f) { v -> onChange { AutoProfile.setBassTransition(it, v, effects) } }
                        GainMeter("Bass", meters?.bassDb ?: 0f, -20f, 12f)
                    }
                    DspProcessor.IMPACT -> Section(proc.label, on = p.enabled && p.impactOn) {
                        LabeledSlider("Impact", song.impactLabel, song.impactPercent, 0f..100f, 1f) { v -> onChange { AutoProfile.setImpact(it, v, effects) } }
                        LabeledSlider("Release", "${song.impactReleaseMs.roundToInt()} ms", song.impactReleaseMs, 25f..1500f, 5f) { v -> onChange { AutoProfile.setRelease(it, v, effects) } }
                        BandMeters(meters?.impactDb, 0f, 12f)
                    }
                    DspProcessor.VOCAL -> Unit
                }
            }
            Section(DEEP_BASS_LABEL, on = p.enabled && p.deepBassOn) {
                LabeledSlider("Amount", p.deepBassLabel, p.deepBassPercent, 0f..100f, 1f) { v -> onChange { it.copy(deepBassPercent = v) } }
                Note(
                    "Makes an octave below the upper bass (23-52 Hz) for songs whose deepest bass is missing or weak, and " +
                       "adds only what's missing: a song with enough deep bass of its own gets nothing. It's new bass, not " +
                       "the original's, so use it to taste. Needs headphones or speakers that reach that low.",
                )
                val added = meters?.deepBassDb
                if (p.enabled && p.deepBassOn && added != null) {
                    Text(deepBassLine(added), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Section(HARSHNESS_LABEL, on = p.enabled && p.harshOn) {
                LabeledSlider("Amount", "${p.harshPercent.roundToInt()} %", p.harshPercent, 0f..100f, 1f) { v -> onChange { it.copy(harshPercent = v) } }
                Note(
                    "Turns down only the moments that stick out, such as sharp \"s\" sounds in a voice, and leaves the rest of " +
                       "the treble alone. It comes last, so it also softens what the other stages sharpen. More acts " +
                       "sooner; if \"s\" starts to sound like \"th\", or cymbals like cloth, use less.",
                )
                val cut = meters?.harshDb
                if (p.enabled && p.harshOn && cut != null) {
                    Text(harshnessLine(cut), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Section("Output", on = p.enabled || p.limiterOn) {
                LabeledSlider("Volume", "${signed(p.volumeDb)} dB", p.volumeDb, -40f..10f, 0.5f) { v -> onChange { it.copy(volumeDb = v) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("True-peak limiter (−1 dBTP)", Modifier.weight(1f))
                    Switch(checked = p.limiterOn, onCheckedChange = { v -> onChange { it.copy(limiterOn = v) } })
                }
                Note(
                    "Keeps the output, including the peaks between samples, at or below −1 dBTP, so rebuilt peaks and " +
                        "EQ boosts never clip your DAC. At a loud peak it turns the song down just enough and holds that " +
                        "level until the song ends, so the volume never pumps; the next song starts at full level again. " +
                        "Until then it doesn't touch the audio. Also guards the Headphone EQ with the engine off; " +
                        "untouched audio stays bit-perfect.",
                )
                if (p.limiterOn && p.boost == 0 && p.processes && meters != null) {
                    val gr = meters?.limiterDb ?: 0f
                    Text(
                        if (gr < -0.05f) "Holding %.1f dB for this song".format(gr) else "Limiter: not limiting",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                val peak = meters?.outputPeak ?: 0f
                val peakDb = if (peak > 0f) 20 * log10(peak) else -100f
                Text(
                    if (meters == null) "Output peak: —" else "Output peak: %.1f dBFS".format(peakDb) + if (peak > 1f) "  OVER" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (peak > 1f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
            Section(BOOST_LABEL, on = p.boost > 0) { BoostSettings(p, perOutput?.output, meters?.limiterDb) { v -> onChange { it.copy(boost = v) } } }
            // Resets the Restoration Engine only; the EQs keep their settings.
            OutlinedButton(onClick = {
                onChange { DspParams(enabled = it.enabled, eqOn = it.eqOn, eq = it.eq, convOn = it.convOn, conv = it.conv, convGainDb = it.convGainDb, boost = it.boost) }
            }) { Text("Reset to defaults") }
        }
    }
}

/**
 * Headphone EQ: which output the EQ follows, the parametric Headphone EQ (OPRA presets, imports) and
 * the Convolution EQ. Each has its own switch, independent of the Restoration Engine.
 */
@Composable
fun HeadphoneEqScreen(
    params: DspParams, outputEqs: OutputEqStore, currentOutput: OutputId?,
    /** For low-volume listening: the output's volume can be read; the volume now is the usual one. */
    volumeKnown: Boolean, onUsualVolume: () -> Unit,
    onChange: ((DspParams) -> DspParams) -> Unit,
) {
    ReleaseAbOnLeave(onChange)
    val p = params
    val eqStore = remember { DesktopEqProfiles() }
    var savedEqs by remember { mutableStateOf(eqStore.load()) }
    var eqNotes by remember { mutableStateOf<List<String>>(emptyList()) }
    var convNotes by remember { mutableStateOf<List<String>>(emptyList()) }
    val scope = rememberCoroutineScope()
    // Stored impulse responses nothing uses any more (not the one in use, nor an output's) go.
    fun pruneResponses(inUse: String) {
        val keep = outputEqs.irFiles() + inUse
        scope.launch(Dispatchers.IO) { ConvolutionFiles.prune(keep) }
    }
    var outputsOn by remember { mutableStateOf(outputEqs.enabled) }
    var remembered by remember { mutableStateOf(outputEqs.outputs()) }
    LaunchedEffect(currentOutput, outputsOn) { remembered = outputEqs.outputs() }
    // Any EQ file, from either section (importEqFile sends it to the right one), read off the UI thread.
    fun importFile(read: () -> ByteArray?, fileName: String, fromConvolution: Boolean) {
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching(read).getOrNull() }
            if (bytes == null) {
                val msg = listOf("Couldn't open that file (or it's over 32 MB).")
                if (fromConvolution) convNotes = msg else eqNotes = msg
                return@launch
            }
            val r = withContext(Dispatchers.IO) { importEqFile(bytes, fileName, fromConvolution) }
            r.change?.let(onChange)
            r.eqNotes?.let { eqNotes = it }
            r.convNotes?.let { convNotes = it }
            r.change?.let { pruneResponses(it(p).conv.irFile) }
        }
    }
    fun pickFile(title: String, fromConvolution: Boolean) {
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        dialog.isVisible = true  // modal
        val dir = dialog.directory
        val name = dialog.file
        if (dir != null && name != null) {
            importFile({ File(dir, name).takeIf { it.length() <= WavReader.MAX_BYTES }?.readBytes() }, name, fromConvolution)
        }
    }
    fun pasteText(fromConvolution: Boolean) {
        val text = runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
        }.getOrNull()
        if (text.isNullOrBlank()) {
            val msg = listOf("The clipboard has no text.")
            if (fromConvolution) convNotes = msg else eqNotes = msg
        } else importFile({ text.encodeToByteArray() }, "", fromConvolution)
    }
    // The convolution filter's curve (a WAV's response takes a moment: worked out off the UI thread).
    var convCurve by remember { mutableStateOf<FloatArray?>(null) }
    LaunchedEffect(p.conv, p.convGainDb) {
        convCurve = null
        val f = p.conv
        convCurve = withContext(Dispatchers.Default) {
            when (f.kind) {
                ConvKind.GRAPHIC -> GraphicEqParser.responseDb(f.graphic, EqProfile.plotFrequencies(), p.convGainDb)
                ConvKind.IMPULSE -> ConvolutionFiles.load(f.irFile)?.responseDb(EqProfile.plotFrequencies(), p.convGainDb)
                ConvKind.NONE -> null
            }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp).padding(bottom = PLAYER_BAR_SPACE),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ScreenTitle("Headphone EQ")
            Note(
                "Corrects your headphones' frequency response. Works on its own, with or without the Restoration Engine. " +
                    "While an EQ is on the music isn't bit-perfect (also with exclusive mode or ASIO), and DSD plays as PCM.",
            )
            // Hold-to-compare: the original without the EQs, crossfeed or the engine, at their loudness.
            if (p.processes) {
                AbButton(p.compare, "A/B: hear the original", "A/B: back to the EQ") { v -> onChange { it.copy(compare = v) } }
                AbNote()
            }
            Section("Crossfeed", on = p.crossfeed > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CROSSFEED_LEVELS.forEachIndexed { i, label ->
                        FilterChip(
                            selected = p.crossfeed == i,
                            onClick = { onChange { it.copy(crossfeed = i) } },
                            label = { Text(label) },
                        )
                    }
                }
                Note(
                    "Headphones put hard-panned instruments in one ear only, which tires on long listens (60s and 70s stereo " +
                        "especially). Crossfeed sends some of each channel's bass to the other ear, as speakers do. Low is subtle, " +
                        "High the strongest. Leave it off for speakers. Works with or without the Restoration Engine.",
                )
            }
            Section(LOW_VOLUME_LABEL, on = p.lowVolumeOn) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Stronger bass at low volume", Modifier.weight(1f))
                    Switch(checked = p.lowVolumeOn, onCheckedChange = { v -> onChange { it.copy(lowVolumeOn = v) } })
                }
                if (p.lowVolumeOn) {
                    LabeledSlider("Amount", "${p.lowVolumePercent.roundToInt()} %", p.lowVolumePercent, 0f..100f, 1f) { v -> onChange { it.copy(lowVolumePercent = v) } }
                    Text(lowVolumeLine(p, volumeKnown), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    if (volumeKnown) OutlinedButton(onClick = onUsualVolume) { Text("This is my usual volume") }
                }
                Note(LOW_VOLUME_NOTE)
            }
            Section("Per output", on = outputsOn) {
                OutputEqSection(
                    enabled = outputsOn, current = currentOutput, remembered = remembered,
                    onEnabled = { v ->
                        outputEqs.setEnabled(v)
                        currentOutput?.let { outputEqs.remember(it, p) }
                        outputsOn = v
                        remembered = outputEqs.outputs()
                    },
                    onForget = { o -> outputEqs.forget(o.key); remembered = outputEqs.outputs(); pruneResponses(p.conv.irFile) },
                )
            }
            Section("Headphone EQ", on = p.eqActive) {
                HeadphoneEqEditor(
                    on = p.eqOn, profile = p.eq, notes = eqNotes, saved = savedEqs,
                    onOn = { v -> onChange { it.copy(eqOn = v) } },
                    onProfile = { e -> eqNotes = emptyList(); onChange { it.copy(eq = e) } },
                    onImportFile = { pickFile("Import EQ (ParametricEQ.txt)", fromConvolution = false) },
                    onPaste = { pasteText(fromConvolution = false) },
                    onCopy = {
                        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(p.eq.toApoText()), null)
                        eqNotes = listOf("Copied as EqualizerAPO text.")
                    },
                    onSave = { savedEqs = eqStore.save(p.eq); eqNotes = listOf("Saved “${p.eq.name}”.") },
                    onDelete = { name -> savedEqs = eqStore.delete(name) },
                    loadPresets = {
                        withContext(Dispatchers.IO) {
                            OpraPresets.load { OpraPresets::class.java.getResourceAsStream("/opra_presets.tsv.gz") ?: error("presets missing") }
                        }
                    },
                    opraLogo = opraLogo,
                )
            }
            Section("Convolution EQ", on = p.convActive) {
                ConvolutionEqEditor(
                    on = p.convOn, filter = p.conv, gainDb = p.convGainDb, curveDb = convCurve, notes = convNotes,
                    onOn = { v -> onChange { it.copy(convOn = v) } },
                    onGain = { g -> onChange { it.copy(convGainDb = g) } },
                    onImportFile = { pickFile("Import impulse response (WAV) or GraphicEQ", fromConvolution = true) },
                    onPaste = { pasteText(fromConvolution = true) },
                    onClear = {
                        convNotes = emptyList()
                        onChange { it.copy(conv = ConvolutionFilter(), convOn = false) }
                        pruneResponses("")
                    },
                )
            }
        }
    }
}

private fun isOn(p: DspParams, proc: DspProcessor) = when (proc) {
    DspProcessor.COMPANDER -> p.companderOn
    DspProcessor.BASS -> p.bassOn
    DspProcessor.IMPACT -> p.impactOn
    DspProcessor.VOCAL -> p.vocalOn
}

private fun setOn(p: DspParams, proc: DspProcessor, on: Boolean) = when (proc) {
    DspProcessor.COMPANDER -> p.copy(companderOn = on)
    DspProcessor.BASS -> p.copy(bassOn = on)
    DspProcessor.IMPACT -> p.copy(impactOn = on)
    DspProcessor.VOCAL -> p.copy(vocalOn = on)
}

private fun signed(v: Float) = if (v > 0f) "+%.1f".format(v).removeSuffix(".0") else "%.1f".format(v).removeSuffix(".0")

@Composable
private fun Section(title: String?, on: Boolean = true, toggle: ((Boolean) -> Unit)? = null, content: @Composable () -> Unit) {
    val fill = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f)
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        colors = CardDefaults.cardColors(
            containerColor = fill,
            contentColor = MaterialTheme.colorScheme.onSurface,  // (not derivable from a translucent colour)
        ),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (toggle != null) Switch(checked = on, onCheckedChange = toggle)
            }
            CompositionLocalProvider(LocalPanelTint provides fill) { content() }
        }
    }
}

@Composable
private fun ChainRow(
    position: Int, label: String, detail: String?, on: Boolean, enabled: Boolean, onToggle: (Boolean) -> Unit,
    handle: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$position", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(28.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.Medium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        handle?.invoke()
        Switch(checked = on, onCheckedChange = onToggle, enabled = enabled, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LabeledSlider(
    label: String, value: String, current: Float, range: ClosedFloatingPointRange<Float>, step: Float,
    onChange: (Float) -> Unit,
) {
    Column {
        Row {
            Text(label, Modifier.weight(1f))
            Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = current, valueRange = range,
            onValueChange = { v -> onChange((Math.round(v / step) * step).coerceIn(range.start, range.endInclusive)) },
        )
    }
}

@Composable
private fun BandMeters(values: FloatArray?, minDb: Float, maxDb: Float) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BAND_NAMES.forEachIndexed { i, name ->
            Box(Modifier.weight(1f)) { GainMeter(name, values?.getOrNull(i) ?: 0f, minDb, maxDb) }
        }
    }
}

/** One bar per meter: down (yellow) / up (red) gain in dB, as on Android and Tetra-Expand's meters. */
@Composable
private fun GainMeter(name: String, db: Float, minDb: Float, maxDb: Float) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        val up = db > 0f
        val frac = if (up) (db / maxDb).coerceIn(0f, 1f) else if (minDb < 0f) (db / minDb).coerceIn(0f, 1f) else 0f
        Box(
            Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(if (up) MeterUp else MeterDown))
        }
        Spacer(Modifier.height(2.dp))
        Text("$name ${signed((db * 10).roundToInt() / 10f)}", style = MaterialTheme.typography.labelSmall)
    }
}

private val MeterUp = Color(0xFFE53935)    // boost (red), the Android colours
private val MeterDown = Color(0xFFFDD835)  // cut (yellow)

/**
 * A loudness-matched A/B button (the original; the changes): tap to switch over and tap again to
 * come back, or hold to listen only while pressed. The chain crossfades in ~20 ms. Leaving the
 * screen switches back (see [ReleaseAbOnLeave]).
 */
@Composable
private fun AbButton(on: Boolean, idleText: String, onText: String, onSet: (Boolean) -> Unit) {
    val set by rememberUpdatedState(onSet)
    val isOn by rememberUpdatedState(on)
    val shape = RoundedCornerShape(20.dp)
    val color = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .padding(top = 10.dp)
            .clip(shape)
            .border(1.dp, color, shape)
            .background(if (on) color.copy(alpha = 0.22f) else Color.Transparent)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    val wasOn = isOn
                    if (!wasOn) set(true)
                    val pressedAt = System.currentTimeMillis()
                    var released = false
                    try {
                        released = tryAwaitRelease()
                    } finally {
                        val tap = released && System.currentTimeMillis() - pressedAt < AB_TAP_MS
                        // A tap on: stays on (switched). A tap while on, a hold, or a cancelled press: back.
                        if (wasOn || !tap) set(false)
                    }
                })
            }
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(if (on) onText else idleText, color = color, style = MaterialTheme.typography.labelLarge)
    }
}

/** Longer than this is a hold (listen while pressed), shorter a tap (switch). */
private const val AB_TAP_MS = 350L

/** Leaving an A/B screen switches back to what the settings play. */
@Composable
private fun ReleaseAbOnLeave(onChange: ((DspParams) -> DspParams) -> Unit) {
    val change by rememberUpdatedState(onChange)
    DisposableEffect(Unit) {
        onDispose { change { if (it.compare || it.delta) it.unheld else it } }
    }
}

/** How the A/B buttons work and what the match is. */
@Composable
private fun AbNote() {
    Text(
        "A/B: tap to switch, or hold to listen while pressed. The original is matched to the same loudness " +
            "(short-term LUFS, measured before Pre-gain and after the engine and EQs), so louder never sounds better.",
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 4.dp),
    )
}

