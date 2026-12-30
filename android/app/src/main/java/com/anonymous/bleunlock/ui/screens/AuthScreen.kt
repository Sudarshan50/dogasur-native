package com.anonymous.bleunlock.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.domain.models.NewAccountInput
import com.anonymous.bleunlock.ui.components.BrandMark
import com.anonymous.bleunlock.ui.components.DogasurButton
import com.anonymous.bleunlock.ui.components.DogasurNotice
import com.anonymous.bleunlock.ui.components.DogasurText
import com.anonymous.bleunlock.ui.components.LabeledField
import com.anonymous.bleunlock.ui.components.NoticeTone
import com.anonymous.bleunlock.ui.components.Segment
import com.anonymous.bleunlock.ui.components.SegmentedControl
import com.anonymous.bleunlock.ui.components.StatusPill
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type

private val ID_PATTERN = Regex("^[a-z0-9_]{3,32}$")

private enum class Field { NAME, ID, PASSWORD }

/** Same rules and wording as the API, so the form answers before a round trip. */
private fun formProblem(creating: Boolean, name: String, id: String, password: String): Pair<Field, String>? {
    val handle = id.trim().lowercase()
    if (creating && name.trim().isEmpty()) return Field.NAME to "Enter your name."
    if (creating && name.trim().replace(Regex("\\s+"), " ").length > 40) return Field.NAME to "Use a shorter name."
    if (handle.isEmpty()) return Field.ID to "Enter your id."
    if (creating && !ID_PATTERN.matches(handle)) return Field.ID to "Use 3 to 32 letters, numbers, or underscores for the id."
    if (password.isEmpty()) return Field.PASSWORD to "Enter your password."
    if (creating && (password.length < 8 || password.length > 64)) return Field.PASSWORD to "Use 8 to 64 characters for the password."
    return null
}

/**
 * M01–M03: leading-aligned mark + DOGASUR lockup, segmented mode, inline
 * correction (no shake). Sign in, or create a rider account when the admin has
 * sign-up open.
 */
@Composable
fun AuthScreen(
    signupsOpen: Boolean,
    busy: Boolean,
    error: String?,
    appVersion: String,
    onSignIn: (id: String, password: String) -> Unit,
    onSignUp: (input: NewAccountInput) -> Unit,
    onClearError: () -> Unit,
    reducedMotion: Boolean = false,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var chosenMode by remember { mutableStateOf("signIn") }
    val mode = if (signupsOpen) chosenMode else "signIn"
    val creating = mode == "signUp"

    var name by remember { mutableStateOf("") }
    var id by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordHidden by remember { mutableStateOf(true) }
    var formError by remember { mutableStateOf<Pair<Field, String>?>(null) }

    val shownError = formError?.second ?: error
    val invalidField = formError?.first

    fun edit(setter: (String) -> Unit): (String) -> Unit = { value ->
        setter(value)
        if (formError != null) formError = null
        if (error != null) onClearError()
    }

    fun submit() {
        if (busy) return
        val problem = formProblem(creating, name, id, password)
        if (problem != null) {
            onClearError()
            formError = problem
            return
        }
        formError = null
        keyboard?.hide()
        if (creating) {
            onSignUp(NewAccountInput(id = id.trim(), name = name, password = password))
        } else {
            onSignIn(id.trim(), password)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding(),
    ) {
        // M01: leading-aligned mark + lockup.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(Spacing.ms),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BrandMark(size = 44.dp, reducedMotion = reducedMotion)
                DogasurText(text = "Dogasur", size = Type.display, weight = FontWeight.Bold, tracking = -0.8f)
            }
            DogasurText(
                text = "Find one nearby. Ride in seconds.",
                size = Type.body,
                color = DogasurColors.TextSecondary,
            )
            StatusPill(label = "v$appVersion · Stable")
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = Radii.lg, topEnd = Radii.lg))
                .background(DogasurColors.Surface)
                .padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            if (signupsOpen) {
                SegmentedControl(
                    segments = listOf(Segment("signIn", "Sign in"), Segment("signUp", "Create account")),
                    selected = mode,
                    onSelect = { next ->
                        if (!busy && next != mode) {
                            formError = null
                            onClearError()
                            chosenMode = next
                        }
                    },
                    enabled = !busy,
                )
            } else {
                DogasurText(
                    text = "New accounts are closed. Ask your admin for a rider ID.",
                    size = Type.label,
                    color = DogasurColors.TextSecondary,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                DogasurText(
                    text = if (creating) "Create your account" else "Welcome back",
                    size = Type.title,
                    weight = FontWeight.Bold,
                    tracking = -0.5f,
                )
                DogasurText(
                    text = if (creating) {
                        "Your name is what the admin sees. Your rider ID is what you sign in with."
                    } else {
                        "Sign in with your rider ID and password."
                    },
                    size = Type.body,
                    color = DogasurColors.TextSecondary,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                if (creating) {
                    LabeledField(
                        label = "Name",
                        value = name,
                        onValueChange = edit { name = it },
                        enabled = !busy,
                        invalid = invalidField == Field.NAME,
                        imeAction = ImeAction.Next,
                    )
                }
                LabeledField(
                    label = "Rider ID",
                    value = id,
                    onValueChange = edit { id = it },
                    enabled = !busy,
                    helper = if (creating) "3–32 letters, numbers, or underscores." else null,
                    invalid = invalidField == Field.ID,
                    imeAction = ImeAction.Next,
                )
                LabeledField(
                    label = "Password",
                    value = password,
                    onValueChange = edit { password = it },
                    enabled = !busy,
                    secure = passwordHidden,
                    onToggleSecure = { passwordHidden = !passwordHidden },
                    helper = if (creating) "8–64 characters." else null,
                    invalid = invalidField == Field.PASSWORD,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Go,
                    onImeAction = { submit() },
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(Spacing.ms)) {
                if (shownError != null) {
                    DogasurNotice(tone = NoticeTone.PROBLEM, text = shownError)
                }
                DogasurButton(
                    label = if (creating) "Create account" else "Sign in",
                    icon = if (creating) Icons.Filled.PersonAdd else Icons.AutoMirrored.Filled.Login,
                    onClick = { submit() },
                    loading = busy,
                    feedback = com.anonymous.bleunlock.ui.Feedback.COMMIT,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
