package com.anonymous.bleunlock.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Motion
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type
import kotlinx.coroutines.launch

private const val HALF_DETENT = 0.55f
private const val FULL_TOP_MARGIN_DP = 12
private const val DISMISS_VELOCITY = 900f

/**
 * M14 bottom sheet: 55% detent, full detent 12dp below the top safe area, a
 * 36×4dp grabber, detent physics on release (spring to the nearest detent or
 * dismiss), scrim tap and back dismiss.
 */
@Composable
fun DogasurSheet(
    visible: Boolean,
    onClose: () -> Unit,
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    if (!visible) return

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val topInset = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    val bottomInset = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }

    val halfPx = with(density) { (screenHeight * HALF_DETENT).toPx() }
    val fullPx = with(density) { (screenHeight - topInset - FULL_TOP_MARGIN_DP.dp).toPx() }

    val progress = remember { Animatable(0f) }
    val sheetHeight = remember { Animatable(halfPx) }

    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(Motion.BASE_MS, easing = Motion.Entrance))
    }

    fun closeAnimated() {
        scope.launch {
            progress.animateTo(0f, tween(Motion.FAST_MS, easing = Motion.Exit))
            onClose()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .alpha(progress.value)
                .background(DogasurColors.Scrim)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { closeAnimated() },
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .graphicsLayer { translationY = (1f - progress.value) * fullPx },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { sheetHeight.value.toDp() })
                    .clip(RoundedCornerShape(topStart = Radii.lg, topEnd = Radii.lg))
                    .background(DogasurColors.Surface),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Spacing.sm)
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { delta ->
                                scope.launch {
                                    sheetHeight.snapTo((sheetHeight.value - delta).coerceIn(halfPx * 0.4f, fullPx))
                                }
                            },
                            onDragStopped = { velocity ->
                                scope.launch {
                                    val current = sheetHeight.value
                                    when {
                                        velocity > DISMISS_VELOCITY || current < halfPx * 0.75f -> closeAnimated()
                                        current > (halfPx + fullPx) / 2f -> sheetHeight.animateTo(fullPx, Motion.panelSpring())
                                        else -> sheetHeight.animateTo(halfPx, Motion.panelSpring())
                                    }
                                }
                            },
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .width(36.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(DogasurColors.TextTertiary),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg)
                            .padding(top = Spacing.ms, bottom = Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            DogasurText(text = title, size = Type.heading, weight = FontWeight.Bold, tracking = -0.4f, maxLines = 1)
                            if (subtitle != null) {
                                DogasurText(text = subtitle, size = Type.label, color = DogasurColors.TextSecondary, maxLines = 1)
                            }
                        }
                        IconButton(icon = Icons.Filled.Close, label = "Close", onClick = { closeAnimated() })
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.lg)
                        .padding(bottom = bottomInset + Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.lg),
                ) {
                    content()
                }
            }
        }
    }
}
