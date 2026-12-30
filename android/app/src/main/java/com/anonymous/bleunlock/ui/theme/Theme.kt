package com.anonymous.bleunlock.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Dogasur design tokens — dark-only canvas, acid accent. */
object DogasurColors {
    val Background = Color(0xFF0D0E0C)
    val Surface = Color(0xFF161814)
    val SurfaceRaised = Color(0xFF1E211C)
    val SurfaceHigh = Color(0xFF2A2E26)
    val Hairline = Color(0x12E8F0DC)
    val Border = Color(0x21E8F0DC)
    val Outline = Color(0x66E8F0DC)
    val TextPrimary = Color(0xFFEDF0E7)
    val TextSecondary = Color(0xFFA9AE9F)
    val TextTertiary = Color(0xFF8C9284)
    val Accent = Color(0xFFC5F25A)
    val AccentSoft = Color(0x1FC5F25A)
    val AccentGlow = Color(0x33C5F25A)
    val OnAccent = Color(0xFF121903)
    val Warning = Color(0xFFFFB547)
    val WarningSoft = Color(0x21FFB547)
    val Danger = Color(0xFFFF6A5C)
    val DangerSoft = Color(0x1FFF6A5C)
    val DangerBorder = Color(0x4DFF6A5C)
    val OnDanger = Color(0xFF220604)
    val Scrim = Color(0xEB040503)
    val Ripple = Color(0x1AEDF0E7)
}

object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val ms = 12.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
    val xxl = 48.dp
}

object Radii {
    val sm = 12.dp
    val md = 20.dp
    val lg = 28.dp
}

object Type {
    val hero = 72.sp
    val display = 34.sp
    val title = 24.sp
    val heading = 20.sp
    val body = 16.sp
    val label = 14.sp
    val caption = 12.sp
    val speedDial = 88.sp
}

/** The motion contract: base 240 / fast 160 / large 360, named curves and springs. */
object Motion {
    const val FAST_MS = 160
    const val BASE_MS = 240
    const val LARGE_MS = 360
    const val REDUCED_MS = 100

    val Entrance = CubicBezierEasing(0.20f, 0.80f, 0.20f, 1f)
    val Exit = CubicBezierEasing(0.40f, 0f, 1f, 1f)
    val InPlace = CubicBezierEasing(0.20f, 0f, 0f, 1f)

    /** Touch spring (press states). */
    fun <T> touchSpring() = spring<T>(stiffness = 289f, dampingRatio = 0.72f)

    /** Moving panels (sheets, drawer, detents). Velocity inherit capped at 1600dp/s by callers. */
    fun <T> panelSpring() = spring<T>(stiffness = 320f, dampingRatio = 0.95f)

    const val PRESS_SCALE_PRIMARY = 0.98f
    const val PRESS_SCALE_CARD = 0.985f
    const val PRESS_SCALE_ICON = 0.94f
    const val PRESS_ANIM_MS = 80
}
