package com.anonymous.bleunlock.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.anonymous.bleunlock.ui.Feedback
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type

/** The one confirmation dialog — destructive actions ask here. */
@Composable
fun ConfirmDialog(
    title: String,
    body: String? = null,
    confirmLabel: String,
    destructive: Boolean = true,
    loading: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radii.lg))
                .background(DogasurColors.SurfaceRaised)
                .border(0.5.dp, DogasurColors.Border, RoundedCornerShape(Radii.lg))
                .padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                DogasurText(text = title, size = Type.heading, weight = FontWeight.Bold, tracking = -0.4f)
                if (body != null) {
                    DogasurText(text = body, size = Type.label, color = DogasurColors.TextSecondary)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                DogasurButton(
                    label = "Cancel",
                    variant = ButtonVariant.TONAL,
                    size = ButtonSize.MD,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                DogasurButton(
                    label = confirmLabel,
                    variant = if (destructive) ButtonVariant.DANGER else ButtonVariant.PRIMARY,
                    size = ButtonSize.MD,
                    onClick = onConfirm,
                    loading = loading,
                    feedback = if (destructive) Feedback.WARNING else Feedback.COMMIT,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
