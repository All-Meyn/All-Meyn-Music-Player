package com.allmeyn.player.ui.glass

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.wexpa.liquidglass.material3.Slider as LiquidSlider
import com.wexpa.liquidglass.material3.Switch as LiquidSwitch

// The controls the shared screens use (desktop/build.gradle.kts, sharedSources). Android draws its own
// with Prismal glass (app/.../ui/glass/Controls.kt); Windows still uses Liquid Glass.

@Composable
fun Slider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) = LiquidSlider(value, onValueChange, modifier, enabled, valueRange, steps, onValueChangeFinished)

@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) =
    LiquidSwitch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
