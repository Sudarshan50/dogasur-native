package com.anonymous.bleunlock.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.R
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Motion

private const val BREATH_MS = 3_200

/** The Dogasur mark in a fixed circle, with an optional breathing halo. */
@Composable
fun BrandMark(size: Dp, modifier: Modifier = Modifier, glow: Boolean = false, reducedMotion: Boolean = false) {
    val infinite = rememberInfiniteTransition(label = "brand")
    val breath by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(BREATH_MS, easing = Motion.InPlace), RepeatMode.Reverse),
        label = "breath",
    )
    val ring = if (size >= 72.dp) 3 else 2
    Box(
        modifier = modifier
            .size(size)
            .semantics { role = Role.Image; contentDescription = "Dogasur" },
        contentAlignment = Alignment.Center,
    ) {
        if (glow && !reducedMotion) {
            val haloSize = size * 2.4f
            Canvas(
                modifier = Modifier
                    .size(haloSize)
                    .alpha(0.7f + breath * 0.3f)
                    .scale(0.94f + breath * 0.08f),
            ) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.3f to DogasurColors.Accent.copy(alpha = 0.22f),
                        1f to DogasurColors.Accent.copy(alpha = 0f),
                        center = center,
                        radius = this.size.minDimension / 2f,
                    ),
                )
            }
        }
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(DogasurColors.SurfaceHigh),
        ) {
            Image(
                painter = painterResource(R.drawable.dogasur_mark),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(size - (ring * 2).dp)
                    .clip(CircleShape),
            )
        }
    }
}
