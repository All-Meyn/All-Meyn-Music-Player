package com.allmeyn.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

// Shared by the Android mini player and the Windows player bar (desktop/build.gradle.kts, sharedSources).

/** How long a press must last to open the Restoration Engine instead of switching it. */
const val RESTORATION_HOLD_MS = 2000L

/**
 * The Restoration Engine's mark ([icon], the "RE" + waveform): a tap switches the engine on or off
 * (copper = on), a 2-second hold opens its settings. While held, a ring fills around the mark.
 * Consumes its own presses, so the bar it sits on (which opens Now playing) doesn't see them.
 */
@Composable
fun RestorationEngineButton(icon: ImageVector, on: Boolean, onToggle: () -> Unit, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val toggle by rememberUpdatedState(onToggle)
    val open by rememberUpdatedState(onOpen)
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val hold = remember { Animatable(0f) }
    val ring = MaterialTheme.colorScheme.primary
    val tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier
            .size(48.dp)
            .semantics {
                role = Role.Switch
                contentDescription = "Restoration Engine"
                stateDescription = if (on) "On" else "Off"
                onClick(label = "Switch on or off") { toggle(); true }
                onLongClick(label = "Open Restoration Engine settings") { open(); true }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    scope.launch { hold.snapTo(0f); hold.animateTo(1f, tween(RESTORATION_HOLD_MS.toInt(), easing = LinearEasing)) }
                    // Up before the time = a tap; still down after it = a hold. (A press dragged off
                    // the button or taken by a scroll is neither.)
                    val result = withTimeoutOrNull(RESTORATION_HOLD_MS) { Released(waitForUpOrCancellation()) }
                    scope.launch { hold.snapTo(0f) }
                    when {
                        result == null -> {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            open()
                            // Swallow the rest of this press.
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                        result.up != null -> {
                            result.up.consume()
                            toggle()
                        }
                    }
                }
            }
            .drawBehind {
                val p = hold.value
                if (p > 0f) {
                    val stroke = 2.5.dp.toPx()
                    drawArc(
                        ring, startAngle = -90f, sweepAngle = 360f * p, useCenter = false,
                        topLeft = Offset(stroke / 2, stroke / 2), size = Size(size.width - stroke, size.height - stroke),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(width = 30.dp, height = 19.dp))
    }
}

private class Released(val up: PointerInputChange?)
