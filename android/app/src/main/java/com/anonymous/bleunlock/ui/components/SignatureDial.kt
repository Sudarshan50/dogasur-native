package com.anonymous.bleunlock.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Motion
import com.anonymous.bleunlock.ui.theme.Type
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private const val SWEEP_MS = 2_400
private const val EXPAND_MS = 600

/** Gauge geometry. Canvas angles: 0° = three o'clock, clockwise positive (clock 220° → canvas 130°). */
private const val ARC_START = 130f
private const val ARC_SWEEP = 280f
private const val ARC_GAP = 360f - ARC_SWEEP
private const val ARC_RADIUS_FRACTION = 0.435f
private const val ARC_STROKE_FRACTION = 0.032f
private const val TRAIL_DEG = 24f

private val RING_FRACTIONS = floatArrayOf(0.98f, 0.68f, 0.38f)

enum class DialMode { SCAN, RIDE }

/**
 * THE signature instrument — one rim, two jobs.
 *
 * SCAN: concentric rings, a 1.5dp acid sweep (one revolution/2400ms linear,
 * 24° trailing decay sector, one pulse per revolution), and the scan-start
 * ring expansion (r32→118 over 600ms, opacity .28→0).
 *
 * RIDE: the same rim opened into the battery gauge — from clock-220° clockwise
 * 280° (gap centered at six), track .032D round caps, active length
 * 280°×charge, five 1×5 index strokes at 0/25/50/75/100%.
 *
 * The M09 handoff morphs scan → ride over 360ms: the rim expands, the sweep is
 * removed, and the bottom 80° opens.
 */
@Composable
fun SignatureDial(
    mode: DialMode,
    size: Dp,
    scanning: Boolean,
    /** Increments on each scan start → replays the M04 expansion. */
    scanGeneration: Int,
    /** 0..1, or null when the charge is unknown (dash, never zero). */
    charge: Float?,
    arcColor: Color,
    /** M13: a known-broken link neutralizes the rim. */
    neutralized: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    centerContent: @Composable () -> Unit = {},
) {
    val handoff = remember { Animatable(if (mode == DialMode.RIDE) 1f else 0f) }
    LaunchedEffect(mode) {
        handoff.animateTo(
            if (mode == DialMode.RIDE) 1f else 0f,
            tween(if (reducedMotion) Motion.REDUCED_MS else Motion.LARGE_MS, easing = Motion.Entrance),
        )
    }

    val infinite = rememberInfiniteTransition(label = "dial")
    val turn by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(SWEEP_MS, easing = LinearEasing), RepeatMode.Restart),
        label = "turn",
    )
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(SWEEP_MS, easing = Motion.Entrance), RepeatMode.Restart),
        label = "pulse",
    )

    var expansion by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(scanGeneration) {
        if (scanGeneration <= 0 || reducedMotion) {
            expansion = 1f
            return@LaunchedEffect
        }
        val anim = Animatable(0f)
        anim.animateTo(1f, tween(EXPAND_MS, easing = Motion.Entrance)) { expansion = value }
    }

    val chargeAnim = remember { Animatable(charge ?: 0f) }
    LaunchedEffect(charge) {
        val target = (charge ?: 0f).coerceIn(0f, 1f)
        if (reducedMotion) {
            chargeAnim.snapTo(target)
        } else {
            chargeAnim.animateTo(target, tween(Motion.LARGE_MS, easing = Motion.Entrance))
        }
    }

    val p = handoff.value
    val showSweep = scanning && !reducedMotion && p < 1f

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(size)) {
            val d = min(this.size.width, this.size.height)
            val center = Offset(d / 2f, d / 2f)
            val scanRadius = d / 2f

            if (p < 1f) {
                val scanAlpha = 1f - p
                val dimAlpha = if (scanning) 1f else 0.45f
                for ((index, fraction) in RING_FRACTIONS.withIndex()) {
                    if (index == RING_FRACTIONS.size - 1) {
                        drawCircle(color = DogasurColors.Surface, radius = scanRadius * fraction - 1f, center = center, alpha = scanAlpha * dimAlpha)
                    }
                    drawCircle(
                        color = if (index == 0) DogasurColors.Border else DogasurColors.Hairline,
                        radius = scanRadius * fraction - 1f,
                        center = center,
                        style = Stroke(width = 1.dp.toPx()),
                        alpha = scanAlpha * dimAlpha,
                    )
                }
                drawLine(DogasurColors.Hairline, Offset(center.x, d * 0.02f), Offset(center.x, d * 0.98f), strokeWidth = 1.dp.toPx(), alpha = scanAlpha * dimAlpha)
                drawLine(DogasurColors.Hairline, Offset(d * 0.02f, center.y), Offset(d * 0.98f, center.y), strokeWidth = 1.dp.toPx(), alpha = scanAlpha * dimAlpha)

                if (expansion < 1f) {
                    val r = (32f + (118f - 32f) * expansion) / 280f * d / 2f
                    drawCircle(
                        color = DogasurColors.Accent,
                        radius = r,
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx()),
                        alpha = 0.28f * (1f - expansion) * scanAlpha,
                    )
                }

                if (showSweep) {
                    drawCircle(
                        color = DogasurColors.Accent,
                        radius = scanRadius * (0.3f + pulse * 0.68f),
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx()),
                        alpha = 0.5f * (1f - pulse) * scanAlpha,
                    )
                    rotate(degrees = turn, pivot = center) {
                        drawArc(
                            brush = Brush.sweepGradient(
                                colorStops = arrayOf(
                                    0f to Color.Transparent,
                                    ((270f - TRAIL_DEG) / 360f) to Color.Transparent,
                                    (270f / 360f) to DogasurColors.Accent.copy(alpha = 0.32f),
                                    1f to DogasurColors.Accent.copy(alpha = 0.32f),
                                ),
                                center = center,
                            ),
                            startAngle = -90f - TRAIL_DEG,
                            sweepAngle = TRAIL_DEG,
                            useCenter = true,
                            alpha = scanAlpha,
                        )
                        drawLine(
                            color = DogasurColors.Accent.copy(alpha = 0.7f),
                            start = center,
                            end = Offset(center.x, 1f),
                            strokeWidth = 1.5.dp.toPx(),
                            cap = StrokeCap.Round,
                            alpha = scanAlpha,
                        )
                    }
                }
            }

            if (p > 0f) {
                // The rim: a full thin circle at p=0 that expands and opens the bottom 80° by p=1.
                val rimRadius = d * ARC_RADIUS_FRACTION
                val rimTopLeft = Offset(center.x - rimRadius, center.y - rimRadius)
                val rimSize = Size(rimRadius * 2f, rimRadius * 2f)
                val strokeWidth = 1.dp.toPx() + (d * ARC_STROKE_FRACTION - 1.dp.toPx()) * p
                val trackStart = 90f + ARC_GAP / 2f * p
                drawArc(
                    color = DogasurColors.SurfaceHigh,
                    startAngle = trackStart,
                    sweepAngle = 360f - ARC_GAP * p,
                    useCenter = false,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                    alpha = p,
                    topLeft = rimTopLeft,
                    size = rimSize,
                )

                if (p >= 0.999f) {
                    for (index in 0..4) {
                        val angleRad = Math.toRadians((ARC_START + ARC_SWEEP * (index / 4f)).toDouble())
                        drawLine(
                            color = DogasurColors.TextTertiary,
                            start = Offset(
                                (center.x + rimRadius * cos(angleRad)).toFloat(),
                                (center.y + rimRadius * sin(angleRad)).toFloat(),
                            ),
                            end = Offset(
                                (center.x + (rimRadius - 5.dp.toPx()) * cos(angleRad)).toFloat(),
                                (center.y + (rimRadius - 5.dp.toPx()) * sin(angleRad)).toFloat(),
                            ),
                            strokeWidth = 1.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }

                    val active = chargeAnim.value.coerceIn(0f, 1f)
                    if (active > 0f) {
                        val activeColor = if (neutralized) DogasurColors.SurfaceHigh else arcColor
                        if (chargeAnim.isRunning && !neutralized && active * ARC_SWEEP > 8f) {
                            drawArc(
                                color = arcColor.copy(alpha = 0.16f),
                                startAngle = ARC_START + ARC_SWEEP * active - 8f,
                                sweepAngle = 8f,
                                useCenter = false,
                                style = Stroke(width = strokeWidth * 2f, cap = StrokeCap.Round),
                                topLeft = rimTopLeft,
                                size = rimSize,
                            )
                        }
                        drawArc(
                            color = activeColor,
                            startAngle = ARC_START,
                            sweepAngle = ARC_SWEEP * active,
                            useCenter = false,
                            style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                            topLeft = rimTopLeft,
                            size = rimSize,
                        )
                    }
                }
            }
        }
        centerContent()
    }
}

/** Gauge center content laid out at the spec's fractional positions. */
@Composable
fun GaugeContent(
    size: Dp,
    speedText: String?,
    chargeText: String?,
    chargeColor: Color,
    modifier: Modifier = Modifier,
) {
    Layout(
        modifier = modifier.size(size),
        content = {
            DialText(text = speedText ?: "—", fontSize = Type.speedDial, weight = FontWeight(650), tracking = (-2).sp, color = DogasurColors.TextPrimary)
            DialText(text = "km/h", fontSize = Type.label, weight = FontWeight(500), tracking = 0.sp, color = DogasurColors.TextSecondary)
            DialText(text = chargeText ?: "—", fontSize = Type.heading, weight = FontWeight(700), tracking = 0.sp, color = chargeColor)
            DialText(text = "BATTERY", fontSize = Type.caption, weight = FontWeight(600), tracking = 0.8.sp, color = DogasurColors.TextSecondary)
        },
    ) { measurables, constraints ->
        val d = min(constraints.maxWidth, constraints.maxHeight)
        val relaxed = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(relaxed) }
        layout(d, d) {
            fun placeCenter(index: Int, fx: Float, fy: Float) {
                val child = placeables[index]
                child.placeRelative(
                    (d * fx - child.width / 2f).toInt(),
                    (d * fy - child.height / 2f).toInt(),
                )
            }
            placeCenter(0, 0.5f, 0.425f)
            placeCenter(1, 0.5f, 0.60f)
            placeCenter(2, 0.5f, 0.795f)
            placeCenter(3, 0.5f, 0.89f)
        }
    }
}

@Composable
private fun DialText(text: String, fontSize: TextUnit, weight: FontWeight, tracking: TextUnit, color: Color) {
    BasicText(
        text = text,
        style = TextStyle(
            color = color,
            fontSize = fontSize,
            fontWeight = weight,
            letterSpacing = tracking,
            fontFeatureSettings = "tnum",
        ),
        maxLines = 1,
    )
}
