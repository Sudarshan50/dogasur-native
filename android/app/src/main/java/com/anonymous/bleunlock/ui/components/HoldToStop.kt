package com.anonymous.bleunlock.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.ui.Feedback
import com.anonymous.bleunlock.ui.haptic
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Motion
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type
import kotlinx.coroutines.delay

private const val HOLD_MS = 1_100
private const val LEAVE_CANCEL_DP = 12
private const val NUDGE_MS = 2_200L

/**
 * M15 hold-to-stop: 1100ms linear real-time fill with a dual-label mask (dark
 * ink over the fill). Cancels on early release, on the pointer leaving by
 * 12dp, or on background (the caller key-cancels). A plain tap shows
 * "Keep holding to stop" for 2.2s. Screen readers get a direct activate
 * action that opens the caller's confirmation instead of the hold.
 */
@Composable
fun HoldToStop(
    label: String,
    busyLabel: String,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Filled.StopCircle,
    loading: Boolean = false,
    enabled: Boolean = true,
    holdMs: Int = HOLD_MS,
    onAccessibleActivate: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val progress = remember { Animatable(0f) }
    var nudge by remember { mutableStateOf(false) }
    val blocked = loading || !enabled

    LaunchedEffect(loading) {
        if (!loading) progress.animateTo(0f, tween(Motion.BASE_MS))
    }
    // Backgrounding or losing the button's enabled state cancels any in-flight hold.
    LaunchedEffect(blocked) {
        if (blocked) progress.snapTo(0f)
    }
    LaunchedEffect(nudge) {
        if (nudge) {
            delay(NUDGE_MS)
            nudge = false
        }
    }

    val text = when {
        loading -> busyLabel
        nudge -> "Keep holding to stop"
        else -> label
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(Radii.md))
            .background(DogasurColors.DangerSoft)
            .border(1.dp, DogasurColors.DangerBorder, RoundedCornerShape(Radii.md))
            .semantics {
                role = Role.Button
                onClick(label = label) {
                    if (!blocked) {
                        if (onAccessibleActivate != null) {
                            onAccessibleActivate()
                        } else {
                            nudge = true
                        }
                    }
                    true
                }
            }
            .pointerInput(blocked, holdMs) {
                if (blocked) return@pointerInput
                val leavePx = LEAVE_CANCEL_DP * density
                awaitEachGesture {
                    val down = awaitFirstDown()
                    haptic(view, Feedback.TAP)
                    // Completion is decided from monotonic pointer-down time + continued ownership (finding 24).
                    val downAt = android.os.SystemClock.elapsedRealtime()
                    var owned = true
                    kotlinx.coroutines.coroutineScope {
                        // The fill animation is a child of this scope; pointer events are collected on the outer one.
                        val fillJob = launch {
                            progress.animateTo(1f, tween(holdMs, easing = LinearEasing))
                        }
                        while (owned) {
                            val held = android.os.SystemClock.elapsedRealtime() - downAt
                            if (held >= holdMs) break
                            val event = kotlinx.coroutines.withTimeoutOrNull(50) { awaitPointerEvent() } ?: continue
                            val main = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
                            if (!main.pressed) {
                                owned = false
                                break
                            }
                            val outside = main.position.x < -leavePx || main.position.x > size.width + leavePx ||
                                main.position.y < -leavePx || main.position.y > size.height + leavePx
                            if (outside) {
                                main.consume()
                                owned = false
                                break
                            }
                        }
                        fillJob.cancel()
                    }
                    val heldMs = android.os.SystemClock.elapsedRealtime() - downAt
                    if (owned && heldMs >= holdMs) {
                        progress.snapTo(1f)
                        haptic(view, Feedback.COMMIT)
                        nudge = false
                        onComplete()
                    } else {
                        // Early release or leave-by-12dp cancels; a quick tap nudges.
                        progress.animateTo(0f, tween(Motion.BASE_MS, easing = Motion.Entrance))
                        nudge = true
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        HoldContent(text = text, icon = icon, color = DogasurColors.Danger, loading = loading)
        // Dual-label mask: the fill carries the same content in dark ink.
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(Radii.md)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.value)
                    .matchParentSize()
                    .background(DogasurColors.Danger),
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(HoldClip(progress.value)),
            contentAlignment = Alignment.Center,
        ) {
            HoldContent(text = text, icon = icon, color = DogasurColors.OnDanger, loading = loading)
        }
    }
}

@Composable
private fun HoldContent(text: String, icon: ImageVector, color: androidx.compose.ui.graphics.Color, loading: Boolean) {
    Row(
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = Spacing.lg),
    ) {
        if (loading) {
            MiniSpinner(color = color)
        } else {
            DogasurIcon(icon, color, 20.dp)
        }
        DogasurText(text = text, size = Type.body, color = color, weight = FontWeight.Bold, tracking = 0.1f, maxLines = 1)
    }
}

/** Clips the dark-ink copy to the fill's leading edge. */
private class HoldClip(private val fraction: Float) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ): androidx.compose.ui.graphics.Outline {
        val width = size.width * fraction.coerceIn(0f, 1f)
        val right = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) width else size.width
        val left = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) 0f else size.width - width
        return androidx.compose.ui.graphics.Outline.Rectangle(androidx.compose.ui.geometry.Rect(left, 0f, right, size.height))
    }
}
