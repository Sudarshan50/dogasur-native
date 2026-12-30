package com.anonymous.bleunlock.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.anonymous.bleunlock.ui.Feedback
import com.anonymous.bleunlock.ui.theme.Spacing

/** Asks for the support password before the Bluetooth log can leave the phone. */
@Composable
fun ShareLogsSheet(
    visible: Boolean,
    password: String,
    sharing: Boolean,
    onClose: () -> Unit,
    onGranted: () -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var hidden by remember { mutableStateOf(true) }
    var wrong by remember { mutableStateOf(false) }

    fun submit() {
        if (draft.isEmpty() || sharing) return
        if (draft != password) {
            wrong = true
            return
        }
        draft = ""
        wrong = false
        onGranted()
    }

    DogasurSheet(visible = visible, title = "Share logs", subtitle = "Enter the support password", onClose = onClose) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            LabeledField(
                label = "Password",
                value = draft,
                onValueChange = {
                    draft = it
                    if (wrong) wrong = false
                },
                secure = hidden,
                onToggleSecure = { hidden = !hidden },
                enabled = !sharing,
                invalid = wrong,
                helper = if (wrong) null else "Asked before the Bluetooth log leaves this phone.",
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                onImeAction = { submit() },
            )
            if (wrong) {
                DogasurNotice(tone = NoticeTone.PROBLEM, text = "That password is not right.")
            }
            DogasurButton(
                label = "Share logs",
                onClick = { submit() },
                loading = sharing,
                enabled = draft.isNotEmpty(),
                feedback = Feedback.COMMIT,
            )
        }
    }
}
