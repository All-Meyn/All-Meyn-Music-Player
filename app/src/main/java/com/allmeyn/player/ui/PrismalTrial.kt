package com.allmeyn.player.ui

// TRIAL (branch trial/prismal-glass): the same parts as HazeTrial.kt, drawn with PrismalAGSL
// (styropyr0/PrismalAGSL, MIT) and its own tab bar and slider. Not for merging as it is.

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.styropyr0.prismal.PrismalBackdrop
import com.styropyr0.prismal.PrismalGlassEffectProvider
import com.styropyr0.prismal.components.PrismalGlassButton
import com.styropyr0.prismal.components.PrismalGlassSlider
import com.styropyr0.prismal.depth.PrismalDepthInset
import com.styropyr0.prismal.depth.PrismalDepthShadow
import com.styropyr0.prismal.drawPrismalGlass
import com.styropyr0.prismal.effects.applyPrismalGlassEffects
import com.styropyr0.prismal.effects.prismalLens
import com.styropyr0.prismal.interactive.PrismalSpringMotion
import com.styropyr0.prismal.shapes.PrismalCapsule
import com.styropyr0.prismal.shapes.PrismalRoundedRectangle
import com.styropyr0.prismal.sources.PrismalGlassLayer
import com.styropyr0.prismal.sources.prismalGlassLayer
import com.styropyr0.prismal.sources.rememberPrismalGlassLayer
import com.styropyr0.prismal.sources.rememberPrismalMergedSource
import com.styropyr0.prismal.sources.rememberPrismalWrappedSource
import com.styropyr0.prismal.specular.PrismalSpecular
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

/**
 * What Prismal's glass looks through: the [background] (surface colour and cover) and the [page] on it.
 * Glass inside the page may only use the background: the page's picture contains that glass itself.
 */
@Stable
class PrismalLayers(val background: PrismalGlassLayer, val page: PrismalGlassLayer, val both: PrismalBackdrop)

val LocalPrismalLayers = staticCompositionLocalOf<PrismalLayers> { error("no Prismal layers") }

@Composable
fun rememberPrismalLayers(): PrismalLayers {
    val surface = MaterialTheme.colorScheme.surface
    // (solid behind the cover: glass over see-through pixels would show the sharp page as well)
    val draw: ContentDrawScope.() -> Unit = remember(surface) { { drawRect(surface); drawContent() } }
    val background = rememberPrismalGlassLayer(onDraw = draw)
    val page = rememberPrismalGlassLayer()
    val both = rememberPrismalMergedSource(background, page)
    return remember(background, page, both) { PrismalLayers(background, page, both) }
}

/** As Haze's in this trial, following Settings → Glass frosting. */
private fun blur(): Dp = GlassFrost.scale(GlassFrost.level, 3f, 12f, 28f).dp
private fun tintAlpha(): Float = GlassFrost.scale(GlassFrost.level, 0.15f, 0.40f, 0.80f)

/** The top bar's glass: only the background lies under it (pages start below the bar), so it samples just that. */
@Composable
private fun Modifier.prismalPanel(corner: Dp): Modifier {
    val density = LocalDensity.current
    val background = LocalPrismalLayers.current.background
    val surface = MaterialTheme.colorScheme.surface
    return drawPrismalGlass(
        backdrop = background,
        shape = { PrismalRoundedRectangle(corner) },
        effects = {
            applyPrismalGlassEffects(
                density, adaptiveLuminance = false, luminance = 0.5f,
                blurRadiusPx = with(density) { blur().toPx() },
                refractionHeightPx = with(density) { 12.dp.toPx() },
                refractionAmountPx = with(density) { 24.dp.toPx() },
            )
        },
        onDrawSurface = { drawRect(surface.copy(alpha = tintAlpha())) },
    )
}

/** The top bar: Material's, with the buttons on Prismal glass. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrismalTopBar(
    title: @Composable () -> Unit,
    navigationIcon: (@Composable () -> Unit)?,
    actions: (@Composable RowScope.() -> Unit)?,
    expandedHeight: Dp,
) {
    TopAppBar(
        title = title,
        navigationIcon = {
            if (navigationIcon != null) Box(Modifier.padding(horizontal = 8.dp).size(48.dp).prismalPanel(24.dp), contentAlignment = Alignment.Center) { navigationIcon() }
        },
        actions = {
            if (actions != null) Row(Modifier.padding(end = 8.dp).height(48.dp).prismalPanel(24.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
        },
        expandedHeight = expandedHeight,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
    )
}

/** The mini player's floating panel (Prismal's button: it lifts and follows the finger while pressed). */
@Composable
fun PrismalPanel(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    PrismalGlassButton(
        onClick = onClick,
        backdrop = LocalPrismalLayers.current.both,
        modifier = modifier,
        height = null,
        shape = { PrismalRoundedRectangle(22.dp) },
        blurRadius = blur(),
        surfaceColor = MaterialTheme.colorScheme.surface.copy(alpha = tintAlpha()),
        contentPadding = PaddingValues(0.dp),
        hapticFeedback = false,
    ) { content() }
}

/**
 * Prismal's floating tab bar with its glass droplet, which can also be dragged from tab to tab.
 *
 * Reworked from PrismalAGSL 1.0.9's PrismalGlassBottomTabs (MIT, Copyright (c) 2026 Saurav Sajeev), which
 * always draws three panes of glass: the bar, a hidden tinted copy of it, and the droplet looking at
 * both. Here the last two exist only while the droplet is touched or moving; at rest it's a plain pill.
 */
@Composable
fun PrismalTabBar(
    selected: Int,
    tabs: List<Pair<String, ImageVector>>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = NavigationBarDefaults.windowInsets,
) {
    val layers = LocalPrismalLayers.current
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val select by rememberUpdatedState(onSelect)
    val now by rememberUpdatedState(selected)
    val scope = rememberCoroutineScope()
    val capsule = remember { { PrismalCapsule() } }
    BoxWithConstraints(
        modifier.fillMaxWidth().windowInsetsPadding(windowInsets).padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val tabWidth = with(density) { (constraints.maxWidth - 8.dp.toPx()) / tabs.size }
        var dragged by remember { mutableStateOf<Int?>(null) }
        val motion = remember(scope, tabs.size, tabWidth) {
            PrismalSpringMotion(
                animationScope = scope, initialValue = now.toFloat(), valueRange = 0f..(tabs.size - 1).toFloat(),
                visibilityThreshold = 0.001f, initialScale = 1f, pressedScale = 78f / 56f,
                onDragStarted = { dragged = value.roundToInt() },
                onDragStopped = {
                    val to = targetValue.roundToInt().coerceIn(0, tabs.size - 1)
                    dragged = null
                    if (to == now) animateToValue(to.toFloat()) else select(to)  // (selecting moves it)
                },
                onDrag = { _, by ->
                    val to = (targetValue + by.x / tabWidth).coerceIn(0f, (tabs.size - 1).toFloat())
                    updateValue(to)
                    dragged = to.roundToInt()
                },
            )
        }
        LaunchedEffect(motion) { snapshotFlow { now }.drop(1).collectLatest { motion.animateToValue(it.toFloat()) } }
        val moving by remember(motion) { derivedStateOf { motion.pressProgress > 0.001f || abs(motion.value - motion.targetValue) > 0.001f } }
        val lit = dragged ?: selected

        @Composable
        fun items(tint: (Int) -> Color, scale: () -> Float, interactive: Boolean, modifier: Modifier) =
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                tabs.forEachIndexed { i, (label, icon) ->
                    Column(
                        Modifier.weight(1f).fillMaxHeight()
                            .then(
                                if (!interactive) Modifier
                                else Modifier.clip(CircleShape).selectable(selected = i == selected, interactionSource = null, indication = null, role = Role.Tab, onClick = { select(i) }),
                            )
                            .graphicsLayer { scaleX = scale(); scaleY = scale() },
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(icon, contentDescription = null, tint = tint(i), modifier = Modifier.size(24.dp))
                        Text(label, color = tint(i), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
            }

        val effects: PrismalGlassEffectProvider.() -> Unit = {
            applyPrismalGlassEffects(
                density, adaptiveLuminance = false, luminance = 0.5f,
                blurRadiusPx = with(density) { blur().toPx() },
                refractionHeightPx = with(density) { 16.dp.toPx() },
                refractionAmountPx = with(density) { 28.dp.toPx() },
            )
        }
        val fill = (if (isSystemInDarkTheme()) Color(0xFF121212) else Color(0xFFFAFAFA)).copy(alpha = 0.4f)

        // The pill at rest lies under the icons; the moving droplet over them.
        val at = Modifier.padding(horizontal = 4.dp).graphicsLayer { translationX = motion.value * tabWidth }.height(56.dp).fillMaxWidth(1f / tabs.size)
        Box(
            Modifier
                .drawPrismalGlass(
                    backdrop = layers.both, shape = capsule, effects = effects,
                    layerBlock = { val s = 1f + 16.dp.toPx() / size.width * motion.pressProgress; scaleX = s; scaleY = s },
                    onDrawSurface = { drawRect(fill) },
                )
                .height(64.dp).fillMaxWidth(),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (!moving) Box(at.clip(CircleShape).background(colors.onSurface.copy(alpha = 0.1f)))
            items({ if (it == lit && !moving) colors.primary else colors.onSurface }, { 1f + 0.05f * motion.pressProgress }, true, Modifier.fillMaxSize().padding(4.dp))
        }
        if (moving) {
            val copy = rememberPrismalGlassLayer()
            // The bar with every tab lit, seen only through the droplet.
            items(
                { colors.primary }, { 1f + 0.14f * motion.pressProgress }, false,
                Modifier.clearAndSetSemantics {}.alpha(0f).prismalGlassLayer(copy)
                    .drawPrismalGlass(backdrop = layers.both, shape = capsule, effects = effects, specular = null, depthShadow = null, onDrawSurface = { drawRect(fill) })
                    .height(56.dp).fillMaxWidth().padding(horizontal = 4.dp),
            )
            val shrunk = rememberPrismalWrappedSource(copy) { draw -> scale(1f - 0.08f * motion.pressProgress, 1f - 0.08f * motion.pressProgress) { draw() } }
            Box(
                Modifier.padding(horizontal = 4.dp).graphicsLayer { translationX = motion.value * tabWidth }
                    .height(56.dp).fillMaxWidth(1f / tabs.size)
                    .drawPrismalGlass(
                        backdrop = rememberPrismalMergedSource(layers.both, shrunk), shape = capsule,
                        effects = {
                            val r = with(density) { 14.dp.toPx() } * motion.pressProgress
                            prismalLens(refractionHeight = r, refractionAmount = r, depthEffect = true, chromaticAberration = 0.45f)
                        },
                        specular = { PrismalSpecular.Default.copy(alpha = motion.pressProgress) },
                        depthShadow = { PrismalDepthShadow(alpha = motion.pressProgress) },
                        depthInset = { PrismalDepthInset(radius = 8.dp * motion.pressProgress, alpha = motion.pressProgress) },
                        layerBlock = {
                            val v = motion.velocity / 10f
                            scaleX = motion.scaleX / (1f - (v * 0.75f).coerceIn(-0.2f, 0.2f))
                            scaleY = motion.scaleY * (1f - (v * 0.25f).coerceIn(-0.2f, 0.2f))
                        },
                        onDrawSurface = {
                            val p = motion.pressProgress
                            drawRect(colors.onSurface.copy(alpha = 0.1f * (1f - p)))
                            drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.21f * p), Color.White.copy(alpha = 0.04f * p))), blendMode = BlendMode.Plus)
                        },
                    ),
            )
        }
        // Always there, so a touch that starts the droplet isn't lost when the glass appears.
        Box(at.then(motion.modifier))
    }
}

/** Prismal's slider for seeking (0..1). It doesn't tell when it's let go or have a disabled state: added here. */
@Composable
fun PrismalSeekSlider(value: Float, onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit, enabled: Boolean) {
    val change by rememberUpdatedState(onValueChange)
    val finish by rememberUpdatedState(onValueChangeFinished)
    val touch = remember { object { var down = false; var changed = false } }
    Box(
        Modifier.fillMaxWidth().height(48.dp).alpha(if (enabled) 1f else 0.4f)
            .seekSemantics(value, enabled) { change(it); finish() }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touch.down = true
                    // Final: after the slider itself has handled the finger lifting.
                    try { do { val e = awaitPointerEvent(PointerEventPass.Final) } while (e.changes.any { it.pressed }) } finally {
                        touch.down = false
                        if (touch.changed) { touch.changed = false; finish() }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        PrismalGlassSlider(
            value = { value.coerceIn(0f, 1f) },
            onValueChange = { change(it); if (touch.down) touch.changed = true else finish() },
            valueRange = 0f..1f,
            visibilityThreshold = 0.001f,
            backdrop = LocalPrismalLayers.current.background,
            hapticFeedback = false,
            accentColor = MaterialTheme.colorScheme.primary,
        )
        if (!enabled) Box(Modifier.fillMaxSize().pointerInput(Unit) {})  // takes the touches
    }
}
