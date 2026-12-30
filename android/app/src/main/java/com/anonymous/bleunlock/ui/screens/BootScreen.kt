package com.anonymous.bleunlock.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.RotateLeft
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.ui.components.BrandMark
import com.anonymous.bleunlock.ui.components.DogasurButton
import com.anonymous.bleunlock.ui.components.DogasurIcon
import com.anonymous.bleunlock.ui.components.DogasurText
import com.anonymous.bleunlock.ui.components.MiniSpinner
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type

/** Shown while the saved sign-in is checked, and when the API cannot be reached. */
@Composable
fun BootScreen(
    problem: String? = null,
    busy: Boolean = false,
    onRetry: (() -> Unit)? = null,
    reducedMotion: Boolean = false,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = Spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BrandMark(size = 96.dp, glow = true, reducedMotion = reducedMotion)
            DogasurText(
                text = "Dogasur",
                size = Type.display,
                weight = FontWeight.Bold,
                tracking = -0.8f,
                modifier = Modifier.padding(top = Spacing.md),
            )
            if (problem != null) {
                Column(
                    modifier = Modifier.padding(top = Spacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    DogasurIcon(Icons.Filled.CloudOff, DogasurColors.Danger, 24.dp)
                    DogasurText(text = problem, size = Type.body, align = androidx.compose.ui.text.style.TextAlign.Center)
                }
            } else {
                Column(
                    modifier = Modifier.padding(top = Spacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    MiniSpinner(color = DogasurColors.Accent, size = 28.dp)
                    DogasurText(text = "Checking your sign-in", size = Type.label, color = DogasurColors.TextSecondary)
                }
            }
        }
        if (problem != null && onRetry != null) {
            Box(modifier = Modifier.padding(horizontal = Spacing.lg).padding(bottom = Spacing.lg)) {
                DogasurButton(label = "Try again", icon = Icons.Filled.RotateLeft, onClick = onRetry, loading = busy, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
