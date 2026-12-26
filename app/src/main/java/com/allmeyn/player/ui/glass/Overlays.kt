package com.allmeyn.player.ui.glass

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.allmeyn.player.ui.GlassFrost
import com.styropyr0.prismal.PrismalBackdrop
import com.styropyr0.prismal.drawPrismalGlass
import com.styropyr0.prismal.effects.applyPrismalGlassEffects
import com.styropyr0.prismal.shapes.PrismalRoundedRectangle
import com.styropyr0.prismal.sources.emptyGlassSource
import com.styropyr0.prismal.sources.prismalGlassLayer
import com.styropyr0.prismal.sources.rememberPrismalGlassLayer
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.material3.DropdownMenuItem as M3DropdownMenuItem

// Menus, dialogs and the sheet: panels of Prismal glass over the app, in the app's own window (a window of
// their own couldn't look through to what's behind it).

/** What's shown over the app, in the order it opened. */
@Stable
private class Overlays {
    val open = mutableStateListOf<Overlay>()
}

@Stable
private class Overlay(locals: CompositionLocalContext, content: @Composable BoxScope.() -> Unit) {
    var locals by mutableStateOf(locals)
    var content by mutableStateOf(content)
}

private val LocalOverlays = staticCompositionLocalOf<Overlays?> { null }

/** The app as the overlays' glass sees it. */
private val LocalScreen = staticCompositionLocalOf<PrismalBackdrop> { emptyGlassSource() }

/** Around the app: draws [content], then whatever is open over it. The app is recorded only while something is. */
@Composable
fun GlassOverlayHost(content: @Composable () -> Unit) {
    val overlays = remember { Overlays() }
    val screen = rememberPrismalGlassLayer()
    CompositionLocalProvider(LocalOverlays provides overlays, LocalScreen provides screen) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().then(if (overlays.open.isNotEmpty()) Modifier.prismalGlassLayer(screen) else Modifier)) { content() }
            overlays.open.forEach { o ->
                key(o) { CompositionLocalProvider(o.locals) { Box(Modifier.fillMaxSize()) { o.content(this) } } }
            }
        }
    }
}

/** Shows [content] over the whole app for as long as this call is composed. */
@Composable
private fun Over(content: @Composable BoxScope.() -> Unit) {
    val overlays = LocalOverlays.current ?: return Box(Modifier.fillMaxSize(), content = content)
    val locals = currentCompositionLocalContext
    val overlay = remember { Overlay(locals, content) }
    overlay.locals = locals
    overlay.content = content
    DisposableEffect(overlay) {
        overlays.open += overlay
        onDispose { overlays.open -= overlay }
    }
}

private val Scrim = Color.Black.copy(alpha = 0.32f)

/** The panel: more frosted and more opaque than the bars, as there's text to read on it. [shown] 0..1 as it opens. */
@Composable
private fun Modifier.panel(corner: Dp, shown: () -> Float): Modifier {
    val density = LocalDensity.current
    val fill = MaterialTheme.colorScheme.surfaceContainerHigh
    val dark = isSystemInDarkTheme()
    return drawPrismalGlass(
        backdrop = LocalScreen.current,
        shape = { PrismalRoundedRectangle(corner) },
        effects = {
            applyPrismalGlassEffects(
                density, adaptiveLuminance = false, luminance = 0.5f,
                blurRadiusPx = with(density) { GlassFrost.scale(GlassFrost.level, 8f, 14f, 28f).dp.toPx() },
                refractionHeightPx = with(density) { 16.dp.toPx() },
                refractionAmountPx = with(density) { 32.dp.toPx() },
            )
        },
        layerBlock = { val p = shown(); alpha = p.coerceIn(0f, 1f); scaleX = 0.92f + 0.08f * p; scaleY = scaleX },
        onDrawSurface = {
            drawRect(fill.copy(alpha = if (dark) GlassFrost.scale(GlassFrost.level, 0.60f, 0.72f, 0.90f) else GlassFrost.scale(GlassFrost.level, 0.55f, 0.68f, 0.90f)))
        },
    ).clickable(interactionSource = null, indication = null) {}  // (a tap on the panel isn't one outside it)
}

@Composable
private fun rememberOpening(): Animatable<Float, *> {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(shown) { shown.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 650f)) }
    return shown
}

@Composable
private fun OnPanel(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)

/**
 * While a dialog is open the keyboard takes room from it, so its buttons stay in reach. (Otherwise Android
 * slides the whole window up just far enough to show the text field, which suits the pages.)
 */
@Composable
private fun KeyboardResizes() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val before = window.attributes.softInputMode
        @Suppress("DEPRECATION")  // (still what makes the keyboard's insets arrive)
        window.setSoftInputMode((before and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { window.setSoftInputMode(before) }
    }
}

/** [content] on a glass panel in the middle of the screen, clear of the keyboard. Back or a tap outside dismisses it. */
@Composable
fun GlassDialog(onDismissRequest: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) = Over {
    BackHandler(onBack = onDismissRequest)
    KeyboardResizes()
    val shown = rememberOpening()
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }.background(Scrim)
            .clickable(interactionSource = null, indication = null, onClick = onDismissRequest),
    )
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.Center) {
        Box(modifier.panel(28.dp) { shown.value }) { OnPanel(content) }
    }
}

/** Material 3's AlertDialog, on glass. */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
) = GlassDialog(onDismissRequest, Modifier.widthIn(min = 280.dp, max = 400.dp)) {
    Column(Modifier.padding(24.dp)) {
        ProvideTextStyle(MaterialTheme.typography.headlineSmall) { Box(Modifier.padding(bottom = 16.dp)) { title() } }
        // (a long list leaves room for the buttons)
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
            ProvideTextStyle(MaterialTheme.typography.bodyMedium) { Box(Modifier.weight(1f, fill = false).padding(bottom = 24.dp)) { text() } }
        }
        Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            dismissButton?.invoke()
            confirmButton()
        }
    }
}

/**
 * Material 3's DropdownMenu, on glass: below the layout it's placed in, from its start; where that would
 * leave the screen, to its end and above it.
 */
@Composable
fun DropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    var anchor by remember { mutableStateOf(Rect.Zero) }
    Layout(Modifier.onGloballyPositioned { c -> c.parentLayoutCoordinates?.let { anchor = it.boundsInRoot() } }) { _, _ -> layout(0, 0) {} }
    if (!expanded) return
    val insets = WindowInsets.safeDrawing
    Over {
        BackHandler(onBack = onDismissRequest)
        val shown = rememberOpening()
        Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = onDismissRequest))
        Column(
            Modifier
                .layout { measurable, window ->
                    val gap = 4.dp.roundToPx()
                    val margin = 8.dp.roundToPx()
                    val top = insets.getTop(this) + margin
                    val bottom = window.maxHeight - insets.getBottom(this) - margin
                    val menu = measurable.measure(
                        Constraints(minWidth = 180.dp.roundToPx(), maxWidth = 280.dp.roundToPx(), maxHeight = (bottom - top).coerceAtLeast(0)),
                    )
                    var x = anchor.left.roundToInt()
                    if (x + menu.width > window.maxWidth - margin) x = anchor.right.roundToInt() - menu.width
                    var y = anchor.bottom.roundToInt() + gap
                    if (y + menu.height > bottom) y = anchor.top.roundToInt() - menu.height - gap
                    layout(window.maxWidth, window.maxHeight) {
                        menu.place(
                            x.coerceIn(margin, maxOf(margin, window.maxWidth - margin - menu.width)),
                            y.coerceIn(top, maxOf(top, bottom - menu.height)),
                        )
                    }
                }
                .panel(24.dp) { shown.value }
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp),
        ) { OnPanel { content() } }
    }
}

@Composable
fun DropdownMenuItem(text: @Composable () -> Unit, onClick: () -> Unit, trailingIcon: @Composable (() -> Unit)? = null) =
    M3DropdownMenuItem(text = text, onClick = onClick, trailingIcon = trailingIcon)

/** A panel that slides up from the bottom. Back, a tap outside or a drag down dismisses it. */
@Composable
fun GlassSheet(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Over {
    val scope = rememberCoroutineScope()
    val shown = remember { Animatable(0f) }
    var height by remember { mutableIntStateOf(1) }
    var pulled by remember { mutableFloatStateOf(0f) }  // px, by the finger
    LaunchedEffect(shown) { shown.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 380f)) }
    fun dismiss() { scope.launch { shown.animateTo(0f, spring(stiffness = 500f)); onDismissRequest() } }
    BackHandler { dismiss() }
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }.background(Scrim)
            .clickable(interactionSource = null, indication = null) { dismiss() },
    )
    Column(
        Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(8.dp).widthIn(max = 640.dp).fillMaxWidth()
            .onSizeChanged { height = it.height.coerceAtLeast(1) }
            .offset { IntOffset(0, (pulled + (1f - shown.value) * (height + 64.dp.roundToPx())).roundToInt()) }
            .draggable(
                rememberDraggableState { by -> pulled = (pulled + by).coerceAtLeast(0f) },
                Orientation.Vertical,
                onDragStopped = { speed ->
                    if (speed > 1200f || (speed > -1200f && pulled > height * 0.3f)) dismiss()
                    else animate(pulled, 0f) { v, _ -> pulled = v }
                },
            )
            .panel(38.dp) { 1f }
            .padding(bottom = 16.dp),
    ) {
        Box(Modifier.align(Alignment.CenterHorizontally).padding(vertical = 10.dp).size(36.dp, 5.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f), CircleShape))
        OnPanel { content() }
    }
}
