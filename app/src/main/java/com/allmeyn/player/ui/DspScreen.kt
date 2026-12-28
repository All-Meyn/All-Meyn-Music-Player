package com.allmeyn.player.ui

import android.content.Context
import com.allmeyn.player.AllMeynApp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.core.net.toUri
import android.provider.Settings
import android.os.PowerManager
import android.content.Intent
import android.content.ActivityNotFoundException
import android.annotation.SuppressLint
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import com.allmeyn.player.ui.glass.OutlinedButton
import com.allmeyn.player.ui.glass.Slider
import com.allmeyn.player.ui.glass.FilterChip
import com.allmeyn.player.ui.glass.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.allmeyn.player.dsp.DspMeters
import com.allmeyn.player.dsp.CROSSFEED_LEVELS
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.DspProcessor
import com.allmeyn.player.dsp.DspSettings
import com.allmeyn.player.dsp.AutoProfile
import com.allmeyn.player.playback.LibraryAnalysis
import com.allmeyn.player.dsp.DECLIPPER_LABEL
import com.allmeyn.player.dsp.DEEP_BASS_LABEL
import com.allmeyn.player.dsp.deepBassLine
import com.allmeyn.player.dsp.HARSHNESS_LABEL
import com.allmeyn.player.dsp.harshnessLine
import com.allmeyn.player.dsp.restoreLabel
import com.allmeyn.player.dsp.ConvKind
import com.allmeyn.player.dsp.ConvolutionFiles
import com.allmeyn.player.dsp.ConvolutionFilter
import com.allmeyn.player.dsp.importEqFile
import com.allmeyn.player.dsp.EqProfile
import com.allmeyn.player.dsp.GraphicEqParser
import com.allmeyn.player.dsp.OpraPresets
import com.allmeyn.player.playback.OutputMonitor
import androidx.compose.runtime.collectAsState
import com.allmeyn.player.R
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import com.allmeyn.player.dsp.WavReader
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.allmeyn.player.dsp.EqProfileStore
import android.content.ClipData
import android.content.ClipboardManager
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlin.math.log10
import kotlin.math.roundToInt

private val BAND_NAMES = listOf("LF", "LMF", "HMF", "HF")

/** The bundled OPRA presets: the build stores them unzipped as presets.tsv; the .gz name is taken too, in case a build keeps it. */
internal fun openOpraPresets(context: Context): java.io.InputStream =
    runCatching { context.assets.open(OpraPresets.ASSET) }.getOrElse { context.assets.open(OpraPresets.ASSET + ".gz") }

/**
 * The Restoration Engine: its switch, the fixed chain (De-clipper first), each stage's settings and
 * meters, and Volume / the true-peak limiter. Changes apply immediately and are saved.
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
            meters = DspSettings.meters
            delay(66)
        }
    }
    val p = params
    // Under auto settings per song the sliders sit at this song's own values (worked out here from its
    // measured effects, so they follow a drag at once), and dragging one shifts every song (AutoProfile).
    val effects = meters?.songEffects?.takeIf { p.enabled && p.autoPerSong }
    val song = effects?.let { AutoProfile.apply(p, it) } ?: p
    val autoBass = AutoProfile.decidesBass(effects)  // auto switches Bass Restoration, not its switch
    val listState = rememberLazyListState()

    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = belowBars(16.dp, 16.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "master") {
            PanelCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    SwitchRow("Restoration Engine", p.enabled, { v -> onChange { it.copy(enabled = v) } })
                    Text(
                        "Restores what mastering and encoding took out: vocal detail, dynamics, bass and impact. " +
                            "Processes the music, so it's no longer bit-perfect while on (also through the USB driver), " +
                            "and DSD plays as PCM. Off = untouched audio again. The Headphone EQ has its own switch.",
                        style = MaterialTheme.typography.bodySmall,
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
                            LibraryAnalysis.progress?.let { (done, total) ->
                                Text(
                                    if (done >= total) "Library: all $total songs analysed" else "Library: $done of $total songs analysed (continues while plugged in)",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            AnalysisStaysOn()
                            Text(
                                "Songs are analysed ahead of playback (and the whole library while plugged in). Each one starts " +
                                    "from your settings, and its Dynamics, Impact, Bass, Presence and Air are corrected for what " +
                                    "the engine measurably does to it: sharper cymbals, tone change, thinner bass, loudness range. Release follows its beat, and the Transitions keep its loudness and bass level. Gentle rates every " +
                                    "song as less squashed, so it's restored less. Those sliders sit at this song's own values; " +
                                    "drag one and other songs move to match.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
        item(key = "chainTitle") {
            Text("Chain", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        }
        // The chain runs in a fixed order: De-clipper, Vocal & Detail, Bass, Impact, Compressor / Expander, Deep Bass, Harshness Control.
        item(key = "chain-declip") {
            PanelCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 12.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("1", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(24.dp))
                    Text(DECLIPPER_LABEL, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Switch(checked = p.declipOn, onCheckedChange = { v -> onChange { it.copy(declipOn = v) } }, enabled = p.enabled)
                }
            }
        }
        itemsIndexed(DspParams.CHAIN, key = { _, proc -> "chain-" + proc.name }) { i, proc ->
            PanelCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 12.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 2}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(24.dp))
                    // (Bass Restoration: auto decides per song, so its switch only shows what this song gets.)
                    val auto = autoBass && proc == DspProcessor.BASS
                    Text(if (auto) proc.label + " (Auto)" else proc.label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Switch(checked = isOn(if (auto) song else p, proc), onCheckedChange = { v -> onChange { setOn(it, proc, v) } }, enabled = p.enabled && !auto)
                }
            }
        }
        item(key = "chain-deepbass") {
            PanelCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 12.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${DspParams.CHAIN.size + 2}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(24.dp))
                    Text(DEEP_BASS_LABEL, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Switch(checked = p.deepBassOn, onCheckedChange = { v -> onChange { it.copy(deepBassOn = v) } }, enabled = p.enabled)
                }
            }
        }
        item(key = "chain-harshness") {
            PanelCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 12.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${DspParams.CHAIN.size + 3}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(24.dp))
                    Text(HARSHNESS_LABEL, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Switch(checked = p.harshOn, onCheckedChange = { v -> onChange { it.copy(harshOn = v) } }, enabled = p.enabled)
                }
            }
        }
        item(key = "pregain") {
            Section("Pre-gain", on = p.enabled && p.preGainDb != 0f) {
                LabeledSlider("Pre-gain", "${signed(p.preGainDb)} dB", p.preGainDb, -12f..0f, 0.5f) { v -> onChange { it.copy(preGainDb = v) } }
                Text(
                    "Turns the music down before the chain, so Impact, Air, rebuilt peaks and boosts have room " +
                        "and the limiter has less to do. The default −8 dB leaves enough room that the limiter rarely has to act; see the usual advice for restoring " +
                        "clipped masters; turn Volume up if you want the level back.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item(key = "declip") {
            Section(DECLIPPER_LABEL, on = p.enabled && (p.declipOn || p.declipAuto)) {
                Text(
                    "Rebuilds the tops of clipped peaks (flattened by loud mastering) from the frequencies of the " +
                        "music around them, before anything else processes it. Rebuilt peaks can go over 0 dBFS, so keep " +
                        "the limiter on. Works on hard clipping in lossless files; MP3/AAC smear the clipped tops, so it " +
                        "finds little there.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Auto: only songs found clipped", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Switch(checked = p.declipAuto, onCheckedChange = { v -> onChange { it.copy(declipAuto = v) } }, enabled = p.enabled && !p.declipOn)
                }
                Text(
                    "Auto: songs the background analysis found clipped are rebuilt, others pass through " +
                        "untouched. Songs are analysed ahead of playback (the next one in the queue).",
                    style = MaterialTheme.typography.bodySmall,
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
        }
        item(key = "vocal") {
            Section(DspProcessor.VOCAL.label, on = p.enabled && p.vocalOn) {
                LabeledSlider("Presence", "${song.presencePercent.roundToInt()} %", song.presencePercent, 0f..100f, 1f) { v -> onChange { AutoProfile.setPresence(it, v, effects) } }
                LabeledSlider("Detail", "${p.detailPercent.roundToInt()} %", p.detailPercent, 0f..100f, 1f) { v -> onChange { it.copy(detailPercent = v) } }
                LabeledSlider("Air", "${song.airPercent.roundToInt()} %", song.airPercent, 0f..100f, 1f) { v -> onChange { AutoProfile.setAir(it, v, effects) } }
                Text(
                    "Works on the centre of the mix, where vocals sit. Presence: crisper consonants and attacks. " +
                        "Detail: lifts quiet passages a little. Air: adds sparkle above 9 kHz, and on " +
                        "MP3/AAC fills in the treble the encoder cut off.",
                    style = MaterialTheme.typography.bodySmall,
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
        }
        item(key = "bass") {
            Section(DspProcessor.BASS.label, on = p.enabled && song.bassOn) {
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
        }
        item(key = "impact") {
            Section(DspProcessor.IMPACT.label, on = p.enabled && p.impactOn) {
                LabeledSlider("Impact", song.impactLabel, song.impactPercent, 0f..100f, 1f) { v -> onChange { AutoProfile.setImpact(it, v, effects) } }
                LabeledSlider("Release", "${song.impactReleaseMs.roundToInt()} ms", song.impactReleaseMs, 25f..1500f, 5f) { v -> onChange { AutoProfile.setRelease(it, v, effects) } }
                BandMeters(meters?.impactDb, 0f, 12f)
            }
        }
        item(key = "compander") {
            Section(DspProcessor.COMPANDER.label, on = p.enabled && p.companderOn) {
                LabeledSlider(
                    "Dynamics", "${signed(song.expansionPercent)} % · ${song.ratioLabel}" +
                        if (song.expansionPercent < 0) " (compress)" else if (song.expansionPercent > 0) " (expand)" else "",
                    song.expansionPercent, -50f..50f, 1f,
                ) { v -> onChange { AutoProfile.setDynamics(it, v, effects) } }
                LabeledSlider("Transition", "${signed(song.transitionDb)} dB from the song", song.transitionDb, -12f..12f, 0.5f) { v -> onChange { AutoProfile.setTransition(it, v, effects) } }
                LabeledSlider("HF Trim", "${signed(p.hfTransitionDb)} dB", p.hfTransitionDb, -10f..10f, 0.5f) { v -> onChange { it.copy(hfTransitionDb = v) } }
                BandMeters(meters?.companderDb, -20f, 12f)
            }
        }
        item(key = "deepbass") {
            Section(DEEP_BASS_LABEL, on = p.enabled && p.deepBassOn) {
                LabeledSlider("Amount", p.deepBassLabel, p.deepBassPercent, 0f..100f, 1f) { v -> onChange { it.copy(deepBassPercent = v) } }
                Text(
                    "Makes an octave below the upper bass (23-52 Hz) for songs whose deepest bass is missing or weak, and " +
                       "adds only what's missing: a song with enough deep bass of its own gets nothing. It's new bass, not " +
                       "the original's, so use it to taste. Needs headphones or speakers that reach that low.",
                    style = MaterialTheme.typography.bodySmall,
                )
                val added = meters?.deepBassDb
                if (p.enabled && p.deepBassOn && added != null) {
                    Text(deepBassLine(added), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        item(key = "harshness") {
            Section(HARSHNESS_LABEL, on = p.enabled && p.harshOn) {
                LabeledSlider("Amount", "${p.harshPercent.roundToInt()} %", p.harshPercent, 0f..100f, 1f) { v -> onChange { it.copy(harshPercent = v) } }
                Text(
                    "Turns down only the moments that stick out, such as sharp \"s\" sounds in a voice, and leaves the rest of " +
                       "the treble alone. It comes last, so it also softens what the other stages sharpen. More acts " +
                       "sooner; if \"s\" starts to sound like \"th\", or cymbals like cloth, use less.",
                    style = MaterialTheme.typography.bodySmall,
                )
                val cut = meters?.harshDb
                if (p.enabled && p.harshOn && cut != null) {
                    Text(harshnessLine(cut), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        item(key = "output") {
            Section("Output", on = p.enabled || p.limiterOn) {
                LabeledSlider("Volume", "${signed(p.volumeDb)} dB", p.volumeDb, -40f..10f, 0.5f) { v -> onChange { it.copy(volumeDb = v) } }
                SwitchRow("True-peak limiter (−1 dBTP)", p.limiterOn, { v -> onChange { it.copy(limiterOn = v) } })
                Text(
                    "Keeps the output, including the peaks between samples, at or below −1 dBTP, so rebuilt peaks and " +
                        "EQ boosts never clip your DAC. At a loud peak it turns the song down just enough and holds that " +
                        "level until the song ends, so the volume never pumps; the next song starts at full level again. " +
                        "Until then it doesn't touch the audio. Also guards the Headphone EQ with the engine off; " +
                        "untouched audio stays bit-perfect.",
                    style = MaterialTheme.typography.bodySmall,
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
        }
        item(key = "boost") {
            Section(BOOST_LABEL, on = p.boost > 0) { BoostSettings(p, perOutput?.output, meters?.limiterDb) { v -> onChange { it.copy(boost = v) } } }
        }
        item(key = "reset") {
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
fun HeadphoneEqScreen(params: DspParams, outputs: OutputMonitor, onChange: ((DspParams) -> DspParams) -> Unit) {
    ReleaseAbOnLeave(onChange)
    val p = params
    val context = LocalContext.current
    val eqStore = remember { EqProfileStore(context.applicationContext) }
    var savedEqs by remember { mutableStateOf(eqStore.load()) }
    var eqNotes by remember { mutableStateOf<List<String>>(emptyList()) }
    var convNotes by remember { mutableStateOf<List<String>>(emptyList()) }
    val scope = rememberCoroutineScope()
    // Stored impulse responses nothing uses any more (not the one in use, nor an output's) go.
    fun pruneResponses() {
        val keep = outputs.store.irFiles() + DspSettings.live.conv.irFile
        scope.launch(Dispatchers.IO) { ConvolutionFiles.prune(keep) }
    }
    // Any EQ file, from either section (see importEqFile). Files are read and stored off the UI thread.
    fun importFile(bytes: ByteArray, fileName: String, fromConvolution: Boolean) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { importEqFile(bytes, fileName, fromConvolution) }
            r.change?.let(onChange)
            r.eqNotes?.let { eqNotes = it }
            r.convNotes?.let { convNotes = it }
            if (r.change != null) pruneResponses()
        }
    }
    val currentOutput by outputs.current.collectAsState()
    val volumeKnown = remember(currentOutput, p) { outputs.volumeKnown() }
    var outputsOn by remember { mutableStateOf(outputs.store.enabled) }
    var remembered by remember { mutableStateOf(outputs.store.outputs()) }
    LaunchedEffect(currentOutput, outputsOn) { remembered = outputs.store.outputs() }
    var importingForConvolution by remember { mutableStateOf(false) }
    val openEq = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }.orEmpty()
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { s -> s.readBytes().takeIf { it.size <= WavReader.MAX_BYTES } }
        }.getOrNull()
        if (bytes == null) {
            val msg = listOf("Couldn't open that file (or it's over 32 MB).")
            if (importingForConvolution) convNotes = msg else eqNotes = msg
        } else importFile(bytes, name, importingForConvolution)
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
    val clipboard = remember { context.getSystemService(ClipboardManager::class.java) }
    val opraLogo = remember { runCatching { ImageBitmap.imageResource(context.resources, R.drawable.opra_logo) }.getOrNull() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = belowBars(16.dp, 16.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "about") {
            PanelCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "Corrects your headphones' frequency response. Works on its own, with or without the Restoration Engine. " +
                            "While an EQ is on the music isn't bit-perfect, and DSD plays as PCM.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    // Hold-to-compare: the original without the EQs, crossfeed or the engine, at their loudness.
                    if (p.processes) {
                        AbButton(p.compare, "A/B: hear the original", "A/B: back to the EQ") { v -> onChange { it.copy(compare = v) } }
                        AbNote()
                    }
                }
            }
        }
        item(key = "crossfeed") {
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
                Text(
                    "Headphones put hard-panned instruments in one ear only, which tires on long listens (60s and 70s stereo " +
                        "especially). Crossfeed sends some of each channel's bass to the other ear, as speakers do. Low is subtle, " +
                        "High the strongest. Leave it off for speakers. Works with or without the Restoration Engine.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item(key = "lowVolume") {
            Section(LOW_VOLUME_LABEL, on = p.lowVolumeOn) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Stronger bass at low volume", Modifier.weight(1f))
                    Switch(checked = p.lowVolumeOn, onCheckedChange = { v -> onChange { it.copy(lowVolumeOn = v) } })
                }
                if (p.lowVolumeOn) {
                    LabeledSlider("Amount", "${p.lowVolumePercent.roundToInt()} %", p.lowVolumePercent, 0f..100f, 1f) { v -> onChange { it.copy(lowVolumePercent = v) } }
                    Text(lowVolumeLine(p, volumeKnown), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    if (volumeKnown) OutlinedButton(onClick = { outputs.setUsualVolume() }) { Text("This is my usual volume") }
                }
                Text(LOW_VOLUME_NOTE, style = MaterialTheme.typography.bodySmall)
            }
        }
        item(key = "outputs") {
            Section("Per output", on = outputsOn) {
                OutputEqSection(
                    enabled = outputsOn, current = currentOutput, remembered = remembered,
                    onEnabled = { v -> outputs.setEnabled(v); outputsOn = v; remembered = outputs.store.outputs() },
                    onForget = { o -> outputs.store.forget(o.key); remembered = outputs.store.outputs(); pruneResponses() },
                )
            }
        }
        item(key = "eq") {
            Section("Headphone EQ", on = p.eqActive) {
                HeadphoneEqEditor(
                    on = p.eqOn, profile = p.eq, notes = eqNotes, saved = savedEqs,
                    onOn = { v -> onChange { it.copy(eqOn = v) } },
                    onProfile = { e -> eqNotes = emptyList(); onChange { it.copy(eq = e) } },
                    onImportFile = { importingForConvolution = false; openEq.launch(arrayOf("text/*", "audio/*", "application/octet-stream")) },
                    onPaste = {
                        val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (text.isNullOrBlank()) eqNotes = listOf("The clipboard has no text.") else importFile(text.encodeToByteArray(), "", false)
                    },
                    onCopy = {
                        clipboard?.setPrimaryClip(ClipData.newPlainText("EQ", p.eq.toApoText()))
                        eqNotes = listOf("Copied as EqualizerAPO text.")
                    },
                    onSave = { savedEqs = eqStore.save(p.eq); eqNotes = listOf("Saved “${p.eq.name}”.") },
                    onDelete = { name -> savedEqs = eqStore.delete(name) },
                    loadPresets = { withContext(Dispatchers.IO) { OpraPresets.load { openOpraPresets(context) } } },
                    opraLogo = opraLogo,
                )
            }
        }
        item(key = "conv") {
            Section("Convolution EQ", on = p.convActive) {
                ConvolutionEqEditor(
                    on = p.convOn, filter = p.conv, gainDb = p.convGainDb, curveDb = convCurve, notes = convNotes,
                    onOn = { v -> onChange { it.copy(convOn = v) } },
                    onGain = { g -> onChange { it.copy(convGainDb = g) } },
                    onImportFile = { importingForConvolution = true; openEq.launch(arrayOf("audio/*", "text/*", "application/octet-stream")) },
                    onPaste = {
                        val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (text.isNullOrBlank()) convNotes = listOf("The clipboard has no text.") else importFile(text.encodeToByteArray(), "", true)
                    },
                    onClear = {
                        convNotes = emptyList()
                        onChange { it.copy(conv = ConvolutionFilter(), convOn = false) }
                        pruneResponses()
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

/**
 * While songs are left to analyse: lets it go on with the app closed and the battery full or at its
 * limit. Android only allows that to apps that may use the battery freely, which it asks the user.
 */
@SuppressLint("BatteryLife")
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)  // (AllMeynApp)
@Composable
private fun AnalysisStaysOn() {
    val context = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        val power = context.getSystemService(PowerManager::class.java)
        ask = !power.isIgnoringBatteryOptimizations(context.packageName) && LibraryAnalysis.left(context.applicationContext as AllMeynApp) > 0
        onPauseOrDispose { }
    }
    if (!ask) return
    Text(
        "With the app closed, Android stops this when the battery is full or at its limit. Allow it to run in the " +
            "background and it goes on for as long as the phone is plugged in.",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedButton(onClick = {
        val asks = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri())
        try {
            context.startActivity(asks)
        } catch (e: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }) { Text("Keep going when the battery is full") }
}

@Composable
private fun Section(title: String, on: Boolean, content: @Composable () -> Unit) {
    PanelCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(if (on) "ON" else "OFF", style = MaterialTheme.typography.labelMedium,
                    color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: String,
    current: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    onValue: (Float) -> Unit,
) {
    Column {
        Row {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = current,
            onValueChange = { v -> onValue((v / step).roundToInt() * step) },
            valueRange = range,
        )
    }
}

/** One bar per band: down (yellow) / up (red) gain in dB, as on Tetra-Expand's meters. */
@Composable
private fun BandMeters(values: FloatArray?, minDb: Float, maxDb: Float) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BAND_NAMES.forEachIndexed { b, name ->
            Box(Modifier.weight(1f)) { GainMeter(name, values?.getOrNull(b) ?: 0f, minDb, maxDb) }
        }
    }
}

@Composable
private fun GainMeter(name: String, db: Float, minDb: Float, maxDb: Float) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        val up = db > 0f
        val frac = if (up) (db / maxDb).coerceIn(0f, 1f) else if (minDb < 0f) (db / minDb).coerceIn(0f, 1f) else 0f
        Box(
            Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(frac)
                    .background(if (up) Color(0xFFE53935) else Color(0xFFFDD835)),
            )
        }
        Spacer(Modifier.height(2.dp))
        Text("$name ${signed((db * 10).roundToInt() / 10f)}", style = MaterialTheme.typography.labelSmall)
    }
}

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

