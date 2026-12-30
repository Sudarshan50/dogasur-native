package com.anonymous.bleunlock.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.ui.Feedback
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type

enum class IconTone { NEUTRAL, ACCENT, DANGER }
enum class ValueTone { DEFAULT, WARNING, DANGER }

private fun resolveIconTone(tone: IconTone): Pair<Color, Color> = when (tone) {
    IconTone.NEUTRAL -> DogasurColors.SurfaceHigh to DogasurColors.TextPrimary
    IconTone.ACCENT -> DogasurColors.AccentSoft to DogasurColors.Accent
    IconTone.DANGER -> DogasurColors.DangerSoft to DogasurColors.Danger
}

/** A rounded card of rows separated by inset hairlines. */
@Composable
fun ListGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    inset: androidx.compose.ui.unit.Dp = Spacing.md,
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        if (title != null) {
            SectionLabel(text = title, trailing = trailing)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radii.md))
                .background(DogasurColors.Surface)
                .border(0.5.dp, DogasurColors.Hairline, RoundedCornerShape(Radii.md)),
        ) {
            content()
        }
    }
}

@Composable
fun HairlineInset(inset: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .padding(start = inset)
            .background(DogasurColors.Border),
    )
}

@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTone: IconTone = IconTone.NEUTRAL,
    value: String? = null,
    valueTone: ValueTone = ValueTone.DEFAULT,
    badge: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    chevron: Boolean = false,
    destructive: Boolean = false,
    loading: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    label: String? = null,
) {
    val (iconBackground, iconColor) = when {
        !enabled -> DogasurColors.SurfaceHigh to DogasurColors.TextTertiary
        destructive -> DogasurColors.DangerSoft to DogasurColors.Danger
        else -> resolveIconTone(iconTone)
    }
    val valueColor = when (valueTone) {
        ValueTone.DEFAULT -> DogasurColors.TextPrimary
        ValueTone.WARNING -> DogasurColors.Warning
        ValueTone.DANGER -> DogasurColors.Danger
    }
    val body: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = Spacing.md, vertical = Spacing.ms),
            horizontalArrangement = Arrangement.spacedBy(Spacing.ms),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(Radii.sm))
                        .background(iconBackground),
                    contentAlignment = Alignment.Center,
                ) {
                    DogasurIcon(icon, iconColor, 18.dp)
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                DogasurText(
                    text = title,
                    size = Type.body,
                    color = when {
                        !enabled -> DogasurColors.TextTertiary
                        destructive -> DogasurColors.Danger
                        value != null -> DogasurColors.TextSecondary
                        else -> DogasurColors.TextPrimary
                    },
                    weight = FontWeight.Medium,
                    maxLines = 1,
                )
                if (subtitle != null) {
                    DogasurText(text = subtitle, size = Type.label, color = DogasurColors.TextSecondary, maxLines = 2)
                }
            }
            if (value != null) {
                DogasurText(text = value, size = Type.body, color = valueColor, weight = FontWeight.SemiBold, maxLines = 1, tabular = true)
            }
            if (badge != null) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 24.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(DogasurColors.SurfaceHigh)
                        .padding(horizontal = Spacing.sm),
                    contentAlignment = Alignment.Center,
                ) {
                    DogasurText(text = badge, size = Type.caption, weight = FontWeight.Bold, tabular = true)
                }
            }
            trailing?.invoke()
            if (loading) {
                MiniSpinner(color = DogasurColors.TextSecondary)
            } else if (chevron) {
                DogasurIcon(Icons.AutoMirrored.Filled.KeyboardArrowRight, DogasurColors.TextTertiary, 18.dp)
            }
        }
    }
    if (onClick != null) {
        Box(modifier = modifier.pressable(scale = 0.985f, feedback = Feedback.TAP, enabled = enabled && !loading, label = label ?: listOfNotNull(title, subtitle, value, badge).joinToString(", "), onClick = onClick)) {
            body()
        }
    } else {
        Box(modifier = modifier) { body() }
    }
}
