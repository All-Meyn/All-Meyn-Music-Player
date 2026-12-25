package com.allmeyn.player.ui

// TRIAL (branch trial/prismal-glass): the same parts as HazeTrial.kt, drawn with PrismalAGSL
// (styropyr0/PrismalAGSL, MIT) and its own tab bar and slider. Not for merging as it is.

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.styropyr0.prismal.PrismalBackdrop
import com.styropyr0.prismal.components.PrismalGlassBottomTab
import com.styropyr0.prismal.components.PrismalGlassBottomTabs
import com.styropyr0.prismal.components.PrismalGlassButton
import com.styropyr0.prismal.components.PrismalGlassSlider
import com.styropyr0.prismal.drawPrismalGlass
import com.styropyr0.prismal.effects.applyPrismalGlassEffects
import com.styropyr0.prismal.shapes.PrismalRoundedRectangle
import com.styropyr0.prismal.sources.PrismalGlassLayer
import com.styropyr0.prismal.sources.rememberPrismalGlassLayer
import com.styropyr0.prismal.sources.rememberPrismalMergedSource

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

@Composable
private fun Modifier.prismalPanel(corner: Dp): Modifier {
    val density = LocalDensity.current
    val layers = LocalPrismalLayers.current
    val surface = MaterialTheme.colorScheme.surface
    return drawPrismalGlass(
        backdrop = layers.both,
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

/** Prismal's floating tab bar: its droplet can also be dragged from tab to tab. */
@Composable
fun PrismalTabBar(
    selected: Int,
    tabs: List<Pair<String, ImageVector>>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = NavigationBarDefaults.windowInsets,
) {
    val now by rememberUpdatedState(selected)
    val index = remember { { now } }  // (the bar starts over when it's given another function)
    val select by rememberUpdatedState(onSelect)
    val tint = MaterialTheme.colorScheme.onSurface
    PrismalGlassBottomTabs(
        selectedTabIndex = index,
        onTabSelected = { select(it) },
        backdrop = LocalPrismalLayers.current.both,
        tabsCount = tabs.size,
        modifier = modifier.fillMaxWidth().windowInsetsPadding(windowInsets).padding(horizontal = 20.dp, vertical = 8.dp),
        dropletContentTint = MaterialTheme.colorScheme.primary,
        blurRadius = blur(),
        hapticFeedback = false,
    ) {
        tabs.forEachIndexed { i, (label, icon) ->
            PrismalGlassBottomTab(onClick = { select(i) }, modifier = Modifier.semantics { this.selected = i == now }) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                Text(label, color = tint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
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
