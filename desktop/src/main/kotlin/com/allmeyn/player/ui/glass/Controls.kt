package com.allmeyn.player.ui.glass

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.DropdownMenu as M3DropdownMenu
import androidx.compose.material3.DropdownMenuItem as M3DropdownMenuItem
import com.wexpa.liquidglass.material3.Slider as LiquidSlider
import com.wexpa.liquidglass.material3.Switch as LiquidSwitch

// The controls the shared screens use (desktop/build.gradle.kts, sharedSources). Android draws its own
// with Prismal glass (app/.../ui/glass); Windows still uses Liquid Glass and Material.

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

@Composable
fun DropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    M3DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest, content = content)

@Composable
fun DropdownMenuItem(text: @Composable () -> Unit, onClick: () -> Unit, trailingIcon: @Composable (() -> Unit)? = null) =
    M3DropdownMenuItem(text = text, onClick = onClick, trailingIcon = trailingIcon)

@Composable
fun GlassDialog(onDismissRequest: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Dialog(onDismissRequest, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).then(modifier), shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, content = content)
    }
