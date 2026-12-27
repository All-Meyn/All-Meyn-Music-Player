@file:OptIn(ExperimentalMaterial3Api::class)

package com.allmeyn.player.ui.glass

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.allmeyn.player.ui.GlassFrost
import com.styropyr0.prismal.depth.PrismalDepthInset
import com.styropyr0.prismal.depth.PrismalDepthShadow
import com.styropyr0.prismal.drawPrismalGlass
import com.styropyr0.prismal.effects.prismalLens
import com.styropyr0.prismal.interactive.PrismalPressRipple
import com.styropyr0.prismal.shapes.PrismalCapsule
import com.styropyr0.prismal.sources.PrismalGlassLayer
import com.styropyr0.prismal.sources.emptyGlassSource
import com.styropyr0.prismal.sources.prismalGlassLayer
import com.styropyr0.prismal.sources.rememberPrismalGlassLayer
import com.styropyr0.prismal.sources.rememberPrismalMergedSource
import com.styropyr0.prismal.sources.rememberPrismalWrappedSource
import com.styropyr0.prismal.specular.PrismalSpecular
import androidx.compose.material3.Button as M3Button
import androidx.compose.material3.FilledIconButton as M3FilledIconButton
import androidx.compose.material3.FilterChip as M3FilterChip
import androidx.compose.material3.Slider as M3Slider

// The pages' buttons, chips, switches and sliders: Material 3's own (their touch handling, keyboard and
// screen reader support) with PrismalAGSL's glass as their surface.
//
// A page can hold dozens of them, so at rest none samples what's behind it: that's the app's blurred
// background, where glass would change nothing you can see. They are a translucent fill with Prismal's lit
// rim. Only a slider's or switch's thumb becomes a real lens, while it's held.
//
// Shared by the Android and Windows apps (desktop/build.gradle.kts, sharedSources).

/** The colour of the card a control lies on, drawn behind it in a held thumb's lens (see PanelCard). */
val LocalPanelTint = compositionLocalOf { Color.Transparent }

/** Whether the app is in its dark colours. */
@Composable
internal fun darkColors(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

@Composable
private fun plainFill(): Color {
    val frost = GlassFrost.level
    return if (darkColors()) Color.White.copy(alpha = GlassFrost.scale(frost, 0.06f, 0.10f, 0.22f))
    else Color.White.copy(alpha = GlassFrost.scale(frost, 0.35f, 0.55f, 0.85f))
}

@Composable
private fun prominentFill(): Color = MaterialTheme.colorScheme.primary.copy(alpha = GlassFrost.scale(GlassFrost.level, 0.70f, 0.80f, 0.92f))

private val Capsule = { PrismalCapsule() }

@Composable
private fun Modifier.glassSurface(fill: Color, enabled: Boolean): Modifier {
    val scope = rememberCoroutineScope()
    val press = remember(scope) { PrismalPressRipple(scope) }
    val color by rememberUpdatedState(if (enabled) fill else fill.copy(alpha = fill.alpha * 0.5f))
    return drawPrismalGlass(
        backdrop = emptyGlassSource(), shape = Capsule, effects = {}, depthShadow = null,
        layerBlock = { val s = 1f + 4.dp.toPx() / size.height.coerceAtLeast(1f) * press.pressProgress; scaleX = s; scaleY = s },
        onDrawSurface = { drawRect(color) },
    ).then(if (enabled) press.modifier.then(press.gestureModifier) else Modifier)
}

/** Without Material's ripple (the glass answers the touch itself) and its extra space around small controls. */
@Composable
private fun Control(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified, LocalRippleConfiguration provides null, content = content)

/** The main action. */
@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    GlassButton(onClick, modifier, enabled, prominentFill(), MaterialTheme.colorScheme.onPrimary, content)

/** Any other action. */
@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    GlassButton(onClick, modifier, enabled, plainFill(), MaterialTheme.colorScheme.primary, content)

@Composable
private fun GlassButton(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, fill: Color, ink: Color, content: @Composable RowScope.() -> Unit) = Control {
    M3Button(
        onClick, modifier.heightIn(min = 44.dp).glassSurface(fill, enabled), enabled, CircleShape,
        ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = ink, disabledContainerColor = Color.Transparent),
        elevation = null, content = content,
    )
}

/** Now playing's play/pause. */
@Composable
fun FilledIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) = Control {
    M3FilledIconButton(
        onClick, modifier.glassSurface(prominentFill(), enabled), enabled, shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onPrimary, disabledContainerColor = Color.Transparent),
        content = content,
    )
}

@Composable
fun FilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier) = Control {
    val ink = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    M3FilterChip(
        selected = selected, onClick = onClick, label = label,
        modifier = modifier.glassSurface(if (selected) prominentFill() else plainFill(), true), shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color.Transparent, selectedContainerColor = Color.Transparent, labelColor = ink, selectedLabelColor = ink,
        ),
        elevation = null, border = null,
    )
}

private val ThumbWidth = 38.dp

/** White at rest; while [held] it grows and turns into a lens over the [track]. */
@Composable
private fun Thumb(held: Boolean, enabled: Boolean, track: PrismalGlassLayer) {
    val lens by animateFloatAsState(if (held && enabled) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 500f), label = "thumb")
    val size = Modifier.size(ThumbWidth, 24.dp)
    val showLens = held && enabled || lens > 0.01f
    if (!showLens) {
        Box(size.background(if (enabled) Color.White else Color(0xFFE5E5EA), CircleShape))
        return
    }
    val density = LocalDensity.current
    val panel = LocalPanelTint.current
    val page = LocalPrismalLayers.current?.background ?: emptyGlassSource()
    val card = rememberPrismalWrappedSource(page, remember(panel) { { draw -> draw(); drawRect(panel) } })
    Box(
        size.drawPrismalGlass(
            backdrop = rememberPrismalMergedSource(card, track), shape = Capsule,
            effects = {
                val p = lens.coerceIn(0f, 1f)
                prismalLens(with(density) { 10.dp.toPx() } * p, with(density) { 14.dp.toPx() } * p, chromaticAberration = 1f)
            },
            specular = { PrismalSpecular.Ambient.copy(alpha = lens.coerceIn(0f, 1f)) },
            depthShadow = { PrismalDepthShadow(radius = 4.dp, color = Color.Black.copy(alpha = 0.05f)) },
            depthInset = { lens.coerceIn(0f, 1f).let { PrismalDepthInset(radius = 4.dp * it, alpha = it) } },
            layerBlock = { val s = 1f + 0.4f * lens; scaleX = s; scaleY = s },
            onDrawSurface = { drawRect(Color.White.copy(alpha = 1f - lens.coerceIn(0f, 1f))) },
        ),
    )
}

@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val offset by animateDpAsState(if (checked) 22.dp else 2.dp, spring(dampingRatio = 0.75f, stiffness = 400f), label = "switch")
    val colors = MaterialTheme.colorScheme
    val color = (if (checked) colors.primary else colors.onSurface.copy(alpha = 0.16f)).let { if (enabled) it else it.copy(alpha = it.alpha * 0.4f) }
    val track = rememberPrismalGlassLayer()
    Box(
        modifier
            .then(if (onCheckedChange != null) Modifier.toggleable(checked, source, null, enabled, Role.Switch, onCheckedChange) else Modifier)
            .size(62.dp, 28.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.size(62.dp, 28.dp).prismalGlassLayer(track).background(color, CircleShape))
        Box(Modifier.offset { IntOffset(offset.roundToPx(), 0) }) { Thumb(pressed, enabled, track) }
    }
}

@Composable
fun Slider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val dragged by source.collectIsDraggedAsState()
    val colors = MaterialTheme.colorScheme
    val dim = if (enabled) 1f else 0.4f
    val track = rememberPrismalGlassLayer()
    M3Slider(
        value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onValueChangeFinished, interactionSource = source, steps = steps,
        thumb = { Thumb(pressed || dragged, enabled, track) },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(6.dp).prismalGlassLayer(track)) {
                val length = valueRange.endInclusive - valueRange.start
                val fraction = if (length > 0f) ((state.value - valueRange.start) / length).coerceIn(0f, 1f) else 0f
                val round = CornerRadius(size.height / 2f)
                val thumb = ThumbWidth.toPx()
                drawRoundRect(colors.onSurface.copy(alpha = 0.16f * dim), cornerRadius = round)
                // To the thumb's centre, which travels from half its width in to half its width short of the end.
                drawRoundRect(colors.primary.copy(alpha = dim), size = Size(thumb / 2f + fraction * (size.width - thumb), size.height), cornerRadius = round)
            }
        },
        valueRange = valueRange,
    )
}
