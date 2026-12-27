package com.allmeyn.player.ui.glass

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.allmeyn.player.ui.GlassFrost
import com.styropyr0.prismal.PrismalBackdrop
import com.styropyr0.prismal.drawPrismalGlass
import com.styropyr0.prismal.effects.applyPrismalGlassEffects
import com.styropyr0.prismal.shapes.PrismalRoundedRectangle
import com.styropyr0.prismal.sources.PrismalGlassLayer
import com.styropyr0.prismal.sources.emptyGlassSource
import com.styropyr0.prismal.sources.rememberPrismalGlassLayer
import com.styropyr0.prismal.sources.rememberPrismalMergedSource

// Shared by the Android and Windows apps (desktop/build.gradle.kts, sharedSources).

/**
 * What Prismal's glass looks through: the [background] (surface colour and cover) and the [page] on it.
 * Glass inside the page may only use the background: the page's picture contains that glass itself.
 */
@Stable
class PrismalLayers(val background: PrismalGlassLayer, val page: PrismalGlassLayer, val both: PrismalBackdrop)

/** Null outside the app's main screen. */
val LocalPrismalLayers = staticCompositionLocalOf<PrismalLayers?> { null }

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

/** Both follow Settings → Appearance → Glass frosting. */
internal fun blur(): Dp = GlassFrost.scale(GlassFrost.level, 3f, 12f, 28f).dp
internal fun tintAlpha(): Float = GlassFrost.scale(GlassFrost.level, 0.15f, 0.40f, 0.80f)

/** A glass panel. Only one that pages run under looks at them too ([overPage]); the rest sample just the background. */
@Composable
fun Modifier.prismalPanel(corner: Dp, overPage: Boolean = false): Modifier {
    val density = LocalDensity.current
    val behind = LocalPrismalLayers.current?.let { if (overPage) it.both else it.background } ?: emptyGlassSource()
    val surface = MaterialTheme.colorScheme.surface
    return drawPrismalGlass(
        backdrop = behind,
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
