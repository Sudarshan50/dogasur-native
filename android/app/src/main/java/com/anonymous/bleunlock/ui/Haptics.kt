package com.anonymous.bleunlock.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

enum class Feedback { SELECT, TAP, COMMIT, SUCCESS, WARNING, ERROR }

/** Fire-and-forget haptics; an enhancement, never an error. */
fun haptic(view: View, kind: Feedback) {
    try {
        val constant = when (kind) {
            Feedback.SELECT -> HapticFeedbackConstants.CLOCK_TICK
            Feedback.TAP -> HapticFeedbackConstants.KEYBOARD_TAP
            Feedback.COMMIT -> HapticFeedbackConstants.LONG_PRESS
            Feedback.SUCCESS ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP
            Feedback.WARNING, Feedback.ERROR ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    } catch (_: Exception) {
    }
}
