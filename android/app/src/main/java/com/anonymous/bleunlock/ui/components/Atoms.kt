package com.anonymous.bleunlock.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalTextStyle
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anonymous.bleunlock.ui.Feedback
import com.anonymous.bleunlock.ui.haptic
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Motion
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type

// ------------------------------------------------------------------ pressable

/**
 * Pressable that shrinks and dims while held (bounded 10% ink, no ripple flash),
 * with the contract's press scales and 80ms attack.
 */
@Composable
fun Modifier.pressable(
    scale: Float = Motion.PRESS_SCALE_CARD,
    feedback: Feedback? = Feedback.TAP,
    enabled: Boolean = true,
    role: Role = Role.Button,
    label: String? = null,
    onClick: () -> Unit,
): Modifier {
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val anim = remember { Animatable(0f) }
    LaunchedEffect(pressed) {
        anim.animateTo(if (pressed) 1f else 0f, tween(Motion.PRESS_ANIM_MS))
    }
    return this
        .semantics(mergeDescendants = true) {
            this.role = role
            if (label != null) contentDescription = label
            if (!enabled) stateDescription = "Disabled"
        }
        .scale(1f - anim.value * (1f - scale))
        .alpha(1f - anim.value * 0.14f)
        .clickable(interactionSource = interactionSource, indication = null, enabled = enabled, role = role) {
            if (feedback != null) haptic(view, feedback)
            onClick()
        }
}

// ------------------------------------------------------------------ text

@Composable
fun DogasurText(
    text: String,
    size: androidx.compose.ui.unit.TextUnit = Type.body,
    color: Color = DogasurColors.TextPrimary,
    weight: FontWeight = FontWeight.Normal,
    tracking: Float = 0f,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    tabular: Boolean = false,
    align: TextAlign? = null,
) {
    BasicText(
        text = text,
        modifier = modifier,
        maxLines = maxLines,
        style = LocalTextStyle.current.copy(
            color = color,
            fontSize = size,
            fontWeight = weight,
            letterSpacing = tracking.sp,
            textAlign = align ?: TextAlign.Unspecified,
            fontFeatureSettings = if (tabular) "tnum" else null,
        ),
    )
}

@Composable
fun DogasurIcon(icon: ImageVector, color: Color, size: Dp, modifier: Modifier = Modifier, label: String? = null) {
    androidx.compose.foundation.Image(
        imageVector = icon,
        contentDescription = label,
        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(color),
        modifier = modifier.size(size),
    )
}

// ------------------------------------------------------------------ buttons

enum class ButtonVariant { PRIMARY, TONAL, DANGER, DANGER_TONAL, GHOST }
enum class ButtonSize { LG, MD, SM }

private val HEIGHT = mapOf(ButtonSize.LG to 56.dp, ButtonSize.MD to 48.dp, ButtonSize.SM to 44.dp)

private fun tone(variant: ButtonVariant): Pair<Color, Color> = when (variant) {
    ButtonVariant.PRIMARY -> DogasurColors.Accent to DogasurColors.OnAccent
    ButtonVariant.TONAL -> DogasurColors.SurfaceRaised to DogasurColors.TextPrimary
    ButtonVariant.DANGER -> DogasurColors.Danger to DogasurColors.OnDanger
    ButtonVariant.DANGER_TONAL -> DogasurColors.DangerSoft to DogasurColors.Danger
    ButtonVariant.GHOST -> Color.Transparent to DogasurColors.TextSecondary
}

@Composable
fun DogasurButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ButtonVariant = ButtonVariant.PRIMARY,
    size: ButtonSize = ButtonSize.LG,
    icon: ImageVector? = null,
    loading: Boolean = false,
    enabled: Boolean = true,
    feedback: Feedback = Feedback.TAP,
) {
    val blocked = loading || !enabled
    val (background, foreground) = tone(variant)
    val animatedBackground by animateColorAsState(background, label = "btn")
    Box(
        modifier = modifier
            .heightIn(min = HEIGHT.getValue(size))
            .clip(RoundedCornerShape(if (size == ButtonSize.SM) Radii.sm else Radii.md))
            .background(animatedBackground)
            .alpha(if (enabled || loading) 1f else 0.4f)
            .pressable(scale = Motion.PRESS_SCALE_PRIMARY, feedback = feedback, enabled = !blocked, label = label, onClick = onClick)
            .padding(horizontal = if (size == ButtonSize.SM) Spacing.md else Spacing.lg),
        contentAlignment = Alignment.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            if (loading) {
                MiniSpinner(color = foreground)
            } else if (icon != null) {
                DogasurIcon(icon, foreground, if (size == ButtonSize.LG) 20.dp else 18.dp)
            }
            DogasurText(
                text = label,
                size = if (size == ButtonSize.LG) Type.body else Type.label,
                color = foreground,
                weight = FontWeight.SemiBold,
                tracking = 0.1f,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun MiniSpinner(color: Color, size: Dp = 18.dp) {
    val infinite = rememberInfiniteTransition(label = "spinner")
    val turn by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = androidx.compose.animation.core.LinearEasing), RepeatMode.Restart),
        label = "turn",
    )
    androidx.compose.foundation.Canvas(modifier = Modifier.size(size)) {
        val stroke = 2.5.dp.toPx()
        val radius = (this.size.minDimension - stroke) / 2f
        drawArc(
            color = color,
            startAngle = turn,
            sweepAngle = 108f,
            useCenter = false,
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
            topLeft = androidx.compose.ui.geometry.Offset(center.x - radius, center.y - radius),
            size = androidx.compose.ui.geometry.Size(radius * 2, radius * 2),
        )
    }
}

@Composable
fun IconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(DogasurColors.SurfaceRaised)
            .border(0.5.dp, DogasurColors.Border, CircleShape)
            .alpha(if (enabled) 1f else 0.4f)
            .pressable(scale = Motion.PRESS_SCALE_ICON, feedback = Feedback.TAP, enabled = enabled && !loading, label = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            MiniSpinner(color = DogasurColors.TextPrimary)
        } else {
            DogasurIcon(icon, DogasurColors.TextPrimary, 20.dp)
        }
    }
}

// ------------------------------------------------------------------ status

enum class PillTone { NEUTRAL, ACCENT, WARNING, DANGER }

/** M11 live-dot halo: 6→14dp, alpha .22→0, 800ms, every 3.2s — only while fresh and in the foreground. */
@Composable
fun LiveDot(color: Color = DogasurColors.Accent, active: Boolean = true, size: Dp = 8.dp) {
    val infinite = rememberInfiniteTransition(label = "livedot")
    val halo by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(800, easing = Motion.Entrance), RepeatMode.Reverse, initialStartOffset = androidx.compose.animation.core.StartOffset(1600)),
        label = "halo",
    )
    Box(modifier = Modifier.size(14.dp), contentAlignment = Alignment.Center) {
        if (active) {
            Box(
                modifier = Modifier
                    .size((6f + halo * 8f).dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.22f * (1f - halo))),
            )
        }
        Box(modifier = Modifier.size(size).clip(CircleShape).background(color))
    }
}

@Composable
fun StatusPill(label: String, tone: PillTone = PillTone.NEUTRAL, live: Boolean = false, modifier: Modifier = Modifier) {
    val (background, color, border) = when (tone) {
        PillTone.NEUTRAL -> Triple(DogasurColors.SurfaceRaised, DogasurColors.TextSecondary, DogasurColors.Outline)
        PillTone.ACCENT -> Triple(DogasurColors.AccentSoft, DogasurColors.Accent, Color.Transparent)
        PillTone.WARNING -> Triple(DogasurColors.WarningSoft, DogasurColors.Warning, Color.Transparent)
        PillTone.DANGER -> Triple(DogasurColors.DangerSoft, DogasurColors.Danger, Color.Transparent)
    }
    Row(
        modifier = modifier
            .heightIn(min = 28.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(background)
            .border(0.5.dp, border, RoundedCornerShape(999.dp))
            .padding(horizontal = Spacing.ms),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (live) LiveDot(color = color, size = 6.dp)
        DogasurText(text = label, size = Type.caption, color = color, weight = FontWeight.Bold, maxLines = 1)
    }
}

// ------------------------------------------------------------------ notice

enum class NoticeTone { INFO, WARNING, PROBLEM }

@Composable
fun DogasurNotice(tone: NoticeTone, text: String, title: String? = null, modifier: Modifier = Modifier) {
    val (icon, color, background, border) = when (tone) {
        NoticeTone.INFO -> Quad(Icons.Filled.Info, DogasurColors.TextSecondary, DogasurColors.SurfaceHigh, DogasurColors.Border)
        NoticeTone.WARNING -> Quad(Icons.Filled.Warning, DogasurColors.Warning, DogasurColors.WarningSoft, Color.Transparent)
        NoticeTone.PROBLEM -> Quad(Icons.Filled.Error, DogasurColors.Danger, DogasurColors.DangerSoft, Color.Transparent)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(Radii.md.let { RoundedCornerShape(it) })
            .background(background)
            .border(0.5.dp, border, RoundedCornerShape(Radii.md))
            .padding(horizontal = Spacing.md, vertical = Spacing.ms),
        horizontalArrangement = Arrangement.spacedBy(Spacing.ms),
    ) {
        DogasurIcon(icon, color, 18.dp, modifier = Modifier.offset(y = 1.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (title != null) {
                DogasurText(text = title, size = Type.label, weight = FontWeight.Bold, color = if (tone != NoticeTone.INFO) color else DogasurColors.TextPrimary)
            }
            DogasurText(text = text, size = Type.label, color = DogasurColors.TextPrimary)
        }
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

// ------------------------------------------------------------------ misc

@Composable
fun DogasurAvatar(name: String, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(DogasurColors.SurfaceHigh)
            .border(0.5.dp, DogasurColors.Border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        DogasurText(
            text = name.trim().firstOrNull()?.uppercase() ?: "?",
            size = (size.value * 0.4f).sp,
            weight = FontWeight.Bold,
        )
    }
}

/** Four ascending bars; `level` 0–4 lights that many. Decorative. */
@Composable
fun SignalBars(level: Int, color: Color = DogasurColors.TextPrimary, modifier: Modifier = Modifier) {
    Row(modifier = modifier.height(18.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
        repeat(4) { index ->
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height((6 + index * 4).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (index < level) color else DogasurColors.Border),
            )
        }
    }
}

@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    large: Boolean = false,
) {
    if (large) {
        Column(modifier = modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Row(
                modifier = Modifier.heightIn(min = 44.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leading?.invoke()
                Box(modifier = Modifier.weight(1f))
                trailing?.invoke()
            }
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                DogasurText(text = title, size = Type.display, weight = FontWeight.Bold, tracking = -0.8f, maxLines = 1)
                if (subtitle != null) {
                    DogasurText(text = subtitle, size = Type.label, color = DogasurColors.TextSecondary, maxLines = 2)
                }
            }
        }
        return
    }
    Row(
        modifier = modifier.heightIn(min = 64.dp).fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.ms),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Column(modifier = Modifier.weight(1f)) {
            DogasurText(text = title, size = Type.heading, weight = FontWeight.Bold, tracking = -0.4f, maxLines = 1)
            if (subtitle != null) {
                DogasurText(text = subtitle, size = Type.label, color = DogasurColors.TextSecondary, maxLines = 1)
            }
        }
        trailing?.invoke()
    }
}

/** Bottom action bar in the thumb zone, clear of the system navigation bar. */
@Composable
fun Dock(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(DogasurColors.Background)
            .padding(horizontal = Spacing.lg)
            .padding(top = Spacing.ms),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        content()
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 24.dp).padding(horizontal = Spacing.xs),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DogasurText(text = text.uppercase(), size = Type.caption, color = DogasurColors.TextSecondary, weight = FontWeight.Bold, tracking = 0.8f)
        trailing?.invoke()
    }
}
