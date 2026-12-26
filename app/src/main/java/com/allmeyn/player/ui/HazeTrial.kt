package com.allmeyn.player.ui

// TRIAL (branch trial/haze-glass): the top bar, tab bar, mini player and seek slider drawn with Haze
// (chrisbanes/haze, Apache-2.0) instead of Liquid Glass, to compare them. Settings → Appearance
// switches between the two. Not for merging as it is.

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.wexpa.liquidglass.GlassOverlay
import com.wexpa.liquidglass.material3.FilterChip
import com.wexpa.liquidglass.material3.Slider
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.GlassTransformTarget
import dev.chrisbanes.haze.glass.OpticalSizeValue
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.math.roundToInt
import com.wexpa.liquidglass.material3.TopAppBar as LiquidTopAppBar

/** Which glass the trial's parts use; remembered. */
enum class GlassLook(val label: String) { CURRENT("Current"), HAZE("Haze"), PRISMAL("Prismal") }

object GlassTrial {
    private const val KEY = "trial_glass_look"
    var look by mutableStateOf(GlassLook.CURRENT)
        private set
    val haze get() = look == GlassLook.HAZE
    val prismal get() = look == GlassLook.PRISMAL

    private fun prefs(c: Context) = c.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    fun load(c: Context) { look = GlassLook.entries.firstOrNull { it.name == prefs(c).getString(KEY, null) } ?: GlassLook.PRISMAL }
    fun set(c: Context, l: GlassLook) { look = l; prefs(c).edit().putString(KEY, l.name).apply() }
}

/**
 * Frames drawn on time and late, per look, from Android's own frame timing: late = the frame wasn't
 * finished by its deadline. Only while a page scrolls: the phone slows down in between, so the few frames
 * it draws then (the turning background) are "late" without anyone seeing it.
 * Android 12 and later (earlier versions don't tell the deadline).
 */
object FrameStats {
    private val counts = AtomicLongArray(GlassLook.entries.size * 2)  // per look: all, late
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
            val at = GlassTrial.look.ordinal * 2
            counts.incrementAndGet(at)
            if (m.getMetric(FrameMetrics.TOTAL_DURATION) > m.getMetric(FrameMetrics.DEADLINE)) counts.incrementAndGet(at + 1)
        }
    }

    fun reset() { for (i in 0 until counts.length()) counts.set(i, 0) }

    fun label(look: GlassLook): String {
        val at = look.ordinal * 2
        val all = counts.get(at)
        if (all < 60) return "not scrolled enough yet"
        return "%.1f %% on time while scrolling (%d frames)".format(100.0 * (all - counts.get(at + 1)) / all, all)
    }
}

/**
 * The trial's bottom bars. The pages' own buttons are still Liquid Glass, which draws above everything
 * that isn't in its overlay, so buttons scrolled under the bars would cover them: the bars go in that
 * overlay too. It stacks in order of appearance: with a new [epoch] (see [GlassStacking]) they enter
 * again, on top, keeping their state. The page still gets their height here, for its padding.
 */
@Composable
fun BarsAbovePage(epoch: Int, bars: @Composable () -> Unit) {
    val density = LocalDensity.current
    val current by rememberUpdatedState(bars)
    val content = remember { movableContentOf { current() } }
    var height by remember { mutableIntStateOf(0) }
    var place by remember { mutableStateOf(Rect.Zero) }
    Box(Modifier.fillMaxWidth().height(with(density) { height.toDp() }).onGloballyPositioned { place = Rect(it.positionInRoot(), it.size.toSize()) })
    key(epoch) {
        GlassOverlay {
            Box(
                Modifier.offset { IntOffset(place.left.roundToInt(), place.top.roundToInt()) }
                    .width(with(density) { place.width.toDp() })
                    .onSizeChanged { height = it.height },
            ) { content() }
        }
    }
}

/** Settings → Appearance: the switch between the two looks, and how smoothly each has drawn. */
@Composable
fun GlassTrialSetting() {
    val context = LocalContext.current
    val activity = LocalActivity.current
    Column {
        Text("Glass style (trial)", fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
        Text(
            "Changes the top bar, tab bar, mini player and the seek slider on Now playing. Everything else stays as it is.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassLook.entries.forEach { look ->
                FilterChip(
                    selected = GlassTrial.look == look,
                    onClick = {
                        if (GlassTrial.look != look) {
                            GlassTrial.set(context, look)
                            // Start the screen afresh (it comes back here): Liquid Glass elements added to a
                            // screen that's already up stay missing or misplaced until something moves.
                            activity?.recreate()
                        }
                    },
                    glass = if (GlassTrial.look == look) AppGlass.prominent() else AppGlass.regular,
                    label = { Text(look.label) },
                )
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            var shown by remember { mutableStateOf(GlassLook.entries.map(FrameStats::label)) }
            LaunchedEffect(Unit) { while (true) { shown = GlassLook.entries.map(FrameStats::label); delay(1_000) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    GlassLook.entries.forEach { Text("${it.label}: ${shown[it.ordinal]}", style = MaterialTheme.typography.bodySmall) }
                }
                TextButton(onClick = { FrameStats.reset() }) { Text("Start over") }
            }
        }
    }
}

/**
 * Haze's Regular glass in [shape], over the app's surface colour. The blur and the tint follow Settings →
 * Glass frosting (read as it draws, so a change shows at once).
 */
@Composable
private fun rememberPanelStyle(shape: RoundedCornerShape, pressScale: Float = 1f): GlassStyle {
    val surface = MaterialTheme.colorScheme.surface
    return remember(shape, surface, pressScale) {
        GlassStyle.regular.then {
            val frost = GlassFrost.level
            shape(shape)
            backgroundColor(surface)
            tint(surface.copy(alpha = GlassFrost.scale(frost, 0.15f, 0.40f, 0.80f)))
            optics(
                GlassOptics.regular.copy(
                    // (Regular's own depth is lower on small surfaces, which leaves sharp detail behind text)
                    depth = OpticalSizeValue.Fixed(1f),
                    blurRadius = OpticalSizeValue.Fixed(GlassFrost.scale(frost, 3f, 12f, 28f).dp),
                ),
            )
            pressed { lightingIntensity(1f); scale(pressScale) }
        }
    }
}

/** The top bar: Liquid Glass's, or (Haze) Material's with the buttons on Haze glass. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrialTopBar(
    input: HazeState,
    title: @Composable () -> Unit,
    navigationIcon: (@Composable () -> Unit)?,
    actions: (@Composable RowScope.() -> Unit)?,
    expandedHeight: Dp,
) {
    if (GlassTrial.prismal) return PrismalTopBar(title, navigationIcon, actions, expandedHeight)
    if (!GlassTrial.haze) {
        LiquidTopAppBar(title = title, navigationIcon = navigationIcon, actions = actions, expandedHeight = expandedHeight)
        return
    }
    val style = rememberPanelStyle(RoundedCornerShape(24.dp))
    TopAppBar(
        title = title,
        navigationIcon = {
            if (navigationIcon != null) Box(Modifier.padding(horizontal = 8.dp).size(48.dp).hazeGlass(HazeInput.Sources(input), style), contentAlignment = Alignment.Center) { navigationIcon() }
        },
        actions = {
            if (actions != null) Row(Modifier.padding(end = 8.dp).height(48.dp).hazeGlass(HazeInput.Sources(input), style), verticalAlignment = Alignment.CenterVertically) { actions() }
        },
        expandedHeight = expandedHeight,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
    )
}

/** The mini player's floating panel. */
@Composable
fun HazePanel(input: HazeState, onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .hazeGlass(HazeInput.Sources(input), rememberPanelStyle(shape, pressScale = 1.02f), interactionSource = source, interactionTransformTarget = GlassTransformTarget.MaterialAndContent)
            .clip(shape)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick),
    ) { content() }
}

/** The floating tab bar: a glass capsule with a tinted pill that slides to the tab. */
@Composable
fun HazeTabBar(
    input: HazeState,
    selected: Int,
    tabs: List<Pair<String, ImageVector>>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = NavigationBarDefaults.windowInsets,
) {
    val shape = RoundedCornerShape(31.dp)
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(windowInsets)
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .height(62.dp)
            .hazeGlass(HazeInput.Sources(input), rememberPanelStyle(shape))
            .clip(shape)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        val width = maxWidth / tabs.size
        val at by animateDpAsState(width * selected, spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow), label = "tab")
        Box(
            Modifier.offset { IntOffset(at.roundToPx(), 0) }.width(width).fillMaxHeight()
                .clip(RoundedCornerShape(27.dp)).background(colors.onSurface.copy(alpha = 0.12f)),
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            tabs.forEachIndexed { i, (label, icon) ->
                val on = i == selected
                val tint = if (on) colors.primary else colors.onSurface
                Column(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(27.dp))
                        .selectable(selected = on, interactionSource = null, indication = null, role = Role.Tab, onClick = { onSelect(i) }),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                    Text(label, color = tint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}

/** Tells screen readers it's a slider (0..1) and lets them move it. */
fun Modifier.seekSemantics(value: Float, enabled: Boolean, onSet: (Float) -> Unit) = semantics {
    progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(0f, 1f), 0f..1f)
    if (!enabled) disabled()
    setProgress { v -> if (enabled) onSet(v.coerceIn(0f, 1f)); enabled }
}

/** The seek slider (0..1): Liquid Glass's, or (Haze) a white thumb that turns to clear glass while held. */
@Composable
fun TrialSlider(value: Float, onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit, enabled: Boolean) {
    if (GlassTrial.prismal) return PrismalSeekSlider(value, onValueChange, onValueChangeFinished, enabled)
    if (!GlassTrial.haze) {
        Slider(value = value, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished, enabled = enabled)
        return
    }
    val colors = MaterialTheme.colorScheme
    val change by rememberUpdatedState(onValueChange)
    val finish by rememberUpdatedState(onValueChangeFinished)
    var held by remember { mutableStateOf(false) }
    var width by remember { mutableFloatStateOf(1f) }
    val thumbW = 38.dp
    val thumbPx = with(LocalDensity.current) { thumbW.toPx() }
    fun at(x: Float) = ((x - thumbPx / 2) / (width - thumbPx).coerceAtLeast(1f)).coerceIn(0f, 1f)
    val white by animateFloatAsState(if (held) 0.08f else 1f, label = "thumb")
    val grow by animateFloatAsState(if (held) 1.35f else 1f, spring(dampingRatio = 0.6f), label = "thumb size")
    val track = rememberHazeState()  // the thumb bends the track under it, not the page
    Box(
        Modifier.fillMaxWidth().height(48.dp)
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .seekSemantics(value, enabled) { change(it); finish() }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                try {
                    detectHorizontalDragGestures(
                        onDragStart = { held = true; change(at(it.x)) },
                        onDragEnd = { held = false; finish() },
                        onDragCancel = { held = false; finish() },
                    ) { c, _ -> change(at(c.position.x)); c.consume() }
                } finally { held = false }
            }
            .pointerInput(enabled) {
                if (enabled) detectTapGestures { change(at(it.x)); finish() }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val fraction = value.coerceIn(0f, 1f)
        val dim = if (enabled) 1f else 0.4f
        Box(Modifier.fillMaxWidth().height(48.dp).hazeSource(track), contentAlignment = Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(colors.onSurface.copy(alpha = 0.16f * dim)))
            Box(
                Modifier.width(with(LocalDensity.current) { (thumbPx / 2 + fraction * (width - thumbPx)).coerceAtLeast(0f).toDp() })
                    .height(6.dp).clip(CircleShape).background(colors.primary.copy(alpha = dim)),
            )
        }
        val shape = RoundedCornerShape(50)
        val lens = remember { GlassStyle.clear.then { shape(RoundedCornerShape(50)) } }
        Box(
            Modifier.offset { IntOffset((fraction * (width - thumbPx)).roundToInt(), 0) }
                .size(thumbW, 24.dp)
                .graphicsLayer { scaleX = grow; scaleY = grow }
                .hazeGlass(HazeInput.Sources(track), lens)
                .clip(shape)
                .background(Color.White.copy(alpha = white * dim)),
        )
    }
}
