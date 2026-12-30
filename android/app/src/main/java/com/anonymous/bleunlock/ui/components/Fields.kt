package com.anonymous.bleunlock.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.ui.Feedback
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Motion
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type

@Composable
fun LabeledField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    secure: Boolean = false,
    onToggleSecure: (() -> Unit)? = null,
    enabled: Boolean = true,
    helper: String? = null,
    invalid: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onImeAction: () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        when {
            invalid -> DogasurColors.Danger
            focused -> DogasurColors.Accent
            else -> DogasurColors.Outline
        },
        label = "field-border",
    )
    val background by animateColorAsState(
        if (focused) DogasurColors.SurfaceRaised else DogasurColors.Surface,
        label = "field-bg",
    )
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        DogasurText(text = label, size = Type.label, color = DogasurColors.TextSecondary, weight = FontWeight.SemiBold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(Radii.md))
                .background(background)
                .border(1.dp, borderColor, RoundedCornerShape(Radii.md))
                .padding(start = Spacing.md)
                .onFocusChanged { focused = it.isFocused },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(color = DogasurColors.TextPrimary, fontSize = Type.body),
                cursorBrush = SolidColor(DogasurColors.Accent),
                visualTransformation = if (secure) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
                keyboardActions = KeyboardActions(onAny = { onImeAction() }),
            )
            if (onToggleSecure != null) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .pressable(scale = 0.9f, feedback = Feedback.SELECT, label = if (secure) "Show password" else "Hide password", onClick = onToggleSecure),
                    contentAlignment = Alignment.Center,
                ) {
                    DogasurIcon(
                        if (secure) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                        DogasurColors.TextSecondary,
                        20.dp,
                    )
                }
            }
        }
        if (helper != null) {
            DogasurText(text = helper, size = Type.caption, color = DogasurColors.TextSecondary)
        }
    }
}

@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(Radii.md))
            .background(DogasurColors.Surface)
            .border(1.dp, DogasurColors.Outline, RoundedCornerShape(Radii.md))
            .padding(horizontal = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.ms),
    ) {
        DogasurIcon(Icons.Filled.Search, DogasurColors.TextTertiary, 18.dp)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = TextStyle(color = DogasurColors.TextPrimary, fontSize = Type.body),
            cursorBrush = SolidColor(DogasurColors.Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    DogasurText(text = placeholder, size = Type.body, color = DogasurColors.TextTertiary, maxLines = 1)
                }
                inner()
            },
        )
        if (value.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .pressable(scale = 0.9f, feedback = Feedback.SELECT, label = label ?: "Clear search", onClick = { onValueChange("") }),
                contentAlignment = Alignment.Center,
            ) {
                DogasurIcon(Icons.Filled.Close, DogasurColors.TextSecondary, 16.dp)
            }
        }
    }
}

class Segment(val key: String, val label: String)

@Composable
fun SegmentedControl(
    segments: List<Segment>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val inset = 4.dp
    val selectedIndex = segments.indexOfFirst { it.key == selected }.coerceAtLeast(0)
    val thumb = remember { Animatable(selectedIndex.toFloat()) }
    LaunchedEffect(selectedIndex, segments.size) {
        thumb.animateTo(selectedIndex.toFloat(), Motion.touchSpring())
    }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val width = maxWidth
        val segmentWidth = (width - inset * 2) / segments.size
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(RoundedCornerShape(Radii.sm))
                .background(DogasurColors.Background)
                .border(0.5.dp, DogasurColors.Hairline, RoundedCornerShape(Radii.sm))
                .padding(inset),
        ) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .size(width = segmentWidth, height = 44.dp)
                    .padding(start = segmentWidth * thumb.value)
                    .clip(RoundedCornerShape(Radii.sm - inset))
                    .background(DogasurColors.SurfaceHigh)
                    .border(0.5.dp, DogasurColors.Border, RoundedCornerShape(Radii.sm - inset)),
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                for (segment in segments) {
                    val isSelected = segment.key == selected
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .width(segmentWidth)
                            .height(44.dp)
                            .pressable(
                                scale = 1f,
                                feedback = Feedback.SELECT,
                                enabled = enabled && !isSelected,
                                role = androidx.compose.ui.semantics.Role.Tab,
                                label = segment.label,
                                onClick = { onSelect(segment.key) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        DogasurText(
                            text = segment.label,
                            size = Type.label,
                            color = if (isSelected) DogasurColors.TextPrimary else DogasurColors.TextSecondary,
                            weight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
