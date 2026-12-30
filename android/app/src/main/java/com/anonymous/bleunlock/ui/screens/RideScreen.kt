package com.anonymous.bleunlock.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Battery1Bar
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Menu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.domain.models.ActiveRide
import com.anonymous.bleunlock.domain.models.VehicleTelemetry
import com.anonymous.bleunlock.services.RideEngine
import com.anonymous.bleunlock.ui.Feedback
import com.anonymous.bleunlock.ui.components.ButtonVariant
import com.anonymous.bleunlock.ui.components.ButtonSize
import com.anonymous.bleunlock.ui.components.ConfirmDialog
import com.anonymous.bleunlock.ui.components.DialMode
import com.anonymous.bleunlock.ui.components.Dock
import com.anonymous.bleunlock.ui.components.DogasurButton
import com.anonymous.bleunlock.ui.components.DogasurNotice
import com.anonymous.bleunlock.ui.components.DogasurText
import com.anonymous.bleunlock.ui.components.GaugeContent
import com.anonymous.bleunlock.ui.components.HoldToStop
import com.anonymous.bleunlock.ui.components.IconButton
import com.anonymous.bleunlock.ui.components.IconTone
import com.anonymous.bleunlock.ui.components.ListGroup
import com.anonymous.bleunlock.ui.components.ListRow
import com.anonymous.bleunlock.ui.components.NoticeTone
import com.anonymous.bleunlock.ui.components.PillTone
import com.anonymous.bleunlock.ui.components.ScreenHeader
import com.anonymous.bleunlock.ui.components.SignatureDial
import com.anonymous.bleunlock.ui.components.StatusPill
import com.anonymous.bleunlock.ui.format.formatElapsed
import com.anonymous.bleunlock.ui.format.groupThousands
import com.anonymous.bleunlock.ui.haptic
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Unified severity (decision M12): <20% amber, ≤15% danger. */
enum class ChargeSeverity { HEALTHY, LOW, CRITICAL }

fun chargeSeverity(socPercent: Double?): ChargeSeverity = when {
    socPercent == null -> ChargeSeverity.HEALTHY
    socPercent <= 15.0 -> ChargeSeverity.CRITICAL
    socPercent < 20.0 -> ChargeSeverity.LOW
    else -> ChargeSeverity.HEALTHY
}

fun chargeColor(severity: ChargeSeverity): androidx.compose.ui.graphics.Color = when (severity) {
    ChargeSeverity.HEALTHY -> DogasurColors.Accent
    ChargeSeverity.LOW -> DogasurColors.Warning
    ChargeSeverity.CRITICAL -> DogasurColors.Danger
}

/** Text stays neutral while healthy; the accent is kept for the arc. */
fun chargeTextColor(severity: ChargeSeverity): androidx.compose.ui.graphics.Color = when (severity) {
    ChargeSeverity.HEALTHY -> DogasurColors.TextPrimary
    else -> chargeColor(severity)
}

/** The Ride instrument — the open rim holds the charge reading, the center holds speed. */
@Composable
fun RideScreen(
    ride: ActiveRide,
    telemetry: VehicleTelemetry?,
    linkLive: Boolean,
    reconnecting: Boolean,
    engineState: RideEngine.State,
    stopPending: Boolean,
    actionableError: String?,
    stopping: Boolean,
    unlocking: Boolean,
    endingOnServer: Boolean,
    error: String?,
    foreground: Boolean,
    onStop: () -> Unit,
    onUnlock: () -> Unit,
    onEndOnServer: () -> Unit,
    onOpenAccount: () -> Unit,
    reducedMotion: Boolean = false,
) {
    val view = LocalView.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var detailsOpen by remember { mutableStateOf(false) }
    var confirmEndOnServer by remember { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            now = System.currentTimeMillis()
        }
    }

    val stoppingNow = stopping || engineState == RideEngine.State.STOPPING
    val soc = telemetry?.socPercent
    val speed = telemetry?.speedKmh
    val severity = chargeSeverity(soc)
    val wheelLocked = telemetry?.wheelLocked == true

    // M12: one haptic per severity per ride.
    var firedLow by remember(ride.rideID) { mutableStateOf(false) }
    var firedCritical by remember(ride.rideID) { mutableStateOf(false) }
    LaunchedEffect(severity, linkLive) {
        if (!linkLive) return@LaunchedEffect
        if (severity == ChargeSeverity.LOW && !firedLow) {
            firedLow = true
            haptic(view, Feedback.WARNING)
        }
        if (severity == ChargeSeverity.CRITICAL && !firedCritical) {
            firedCritical = true
            haptic(view, Feedback.ERROR)
        }
    }

    val elapsed = formatElapsed(now - ride.startedAt)
    val configuration = LocalConfiguration.current
    val dialSize = minOf(configuration.screenWidthDp - 48, 320, (configuration.screenHeightDp * 0.43f).toInt()).dp

    // M13: signal loss → dashes, neutral rim, elapsed keeps running.
    val live = linkLive && engineState == RideEngine.State.HELD
    val speedText = if (live) speed?.let { "${it.roundToInt()}" } else null
    val chargeText = if (live) soc?.let { "${it.roundToInt()}%" } else null

    // State hierarchy: Stopping > connection > fault/locked-wheel > low charge > ordinary.
    val states = buildList {
        if (telemetry?.wheelLocked == false) add("Unlocked")
        if (telemetry?.ignitionOn == true) add("Powered on")
        if (telemetry?.ignitionOn == false) add("Powered off")
    }
    val stateLine = when {
        stoppingNow -> "Ending ride…"
        stopPending -> "Stop pending — hold to retry"
        reconnecting -> "Reconnecting…"
        telemetry?.faultActive == true -> "Fault reported"
        severity != ChargeSeverity.HEALTHY && live -> if (severity == ChargeSeverity.CRITICAL) "Critical battery" else "Low battery"
        else -> states.joinToString(" · ")
    }

    Column(modifier = Modifier.fillMaxSize().background(DogasurColors.Background)) {
        ScreenHeader(
            title = ride.name,
            subtitle = "Ride in progress",
            leading = { IconButton(icon = Icons.Filled.Menu, label = "Open menu", onClick = onOpenAccount) },
            trailing = {
                when {
                    live -> StatusPill(label = "Live", tone = PillTone.ACCENT, live = foreground)
                    stoppingNow -> StatusPill(label = "Stopping", tone = PillTone.DANGER)
                    engineState == RideEngine.State.CONNECTING || engineState == RideEngine.State.DISCOVERING ||
                        engineState == RideEngine.State.HANDSHAKING || engineState == RideEngine.State.COMMANDED ->
                        StatusPill(label = "Unlocking", tone = PillTone.ACCENT, live = true)
                }
            },
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(vertical = Spacing.sm),
                contentAlignment = Alignment.Center,
            ) {
                SignatureDial(
                    mode = DialMode.RIDE,
                    size = dialSize,
                    scanning = false,
                    scanGeneration = 0,
                    charge = if (live) soc?.let { (it / 100f).toFloat() } else null,
                    arcColor = chargeColor(severity),
                    neutralized = !live,
                    reducedMotion = reducedMotion,
                ) {
                    GaugeContent(
                        size = dialSize,
                        speedText = speedText,
                        chargeText = chargeText,
                        chargeColor = chargeTextColor(severity),
                    )
                }
            }

            DogasurText(text = elapsed, size = Type.heading, weight = FontWeight.SemiBold, tabular = true)

            if (wheelLocked && live) {
                DogasurNotice(tone = NoticeTone.WARNING, text = "Wheel locked. Unlock again to keep riding.")
            } else if (stateLine.isNotEmpty()) {
                DogasurText(
                    text = stateLine,
                    size = Type.label,
                    color = when {
                        stoppingNow || stopPending -> DogasurColors.Danger
                        reconnecting -> DogasurColors.Warning
                        severity != ChargeSeverity.HEALTHY && live -> chargeColor(severity)
                        else -> DogasurColors.TextSecondary
                    },
                    align = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }

            if (telemetry != null && live) {
                RideMetrics(telemetry)
            } else if (!live) {
                DogasurText(
                    text = "Stay near the bike. If the connection drops, unlock again. Ride time keeps running.",
                    size = Type.body,
                    color = DogasurColors.TextSecondary,
                    align = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }

            if (telemetry != null) {
                ListGroup {
                    ListRow(
                        title = "Battery details",
                        subtitle = "Voltage, temperature and controller",
                        icon = if (severity == ChargeSeverity.HEALTHY) Icons.Filled.BatteryFull else Icons.Filled.Battery1Bar,
                        iconTone = if (severity == ChargeSeverity.HEALTHY) IconTone.NEUTRAL else IconTone.DANGER,
                        trailing = {
                            if (telemetry.faultActive == true) {
                                StatusPill(label = "Fault", tone = PillTone.DANGER)
                            }
                        },
                        chevron = true,
                        onClick = { detailsOpen = true },
                        label = "Battery details",
                    )
                }
            }

            DogasurButton(
                label = "Away from the bike? End on server",
                variant = ButtonVariant.GHOST,
                size = ButtonSize.SM,
                onClick = { confirmEndOnServer = true },
                loading = endingOnServer,
                enabled = !stoppingNow && !unlocking && !endingOnServer,
                feedback = Feedback.SELECT,
            )
        }

        Dock {
            if (error != null) {
                DogasurNotice(tone = NoticeTone.PROBLEM, text = error)
            }
            if (actionableError != null) {
                DogasurNotice(tone = NoticeTone.PROBLEM, text = actionableError)
            }
            DogasurButton(
                label = if (unlocking) "Unlocking…" else "Unlock again",
                icon = Icons.Filled.LockOpen,
                variant = ButtonVariant.TONAL,
                onClick = onUnlock,
                loading = unlocking,
                enabled = !stoppingNow && !unlocking && !endingOnServer,
                modifier = Modifier.fillMaxWidth(),
            )
            HoldToStop(
                label = "Hold to stop ride",
                busyLabel = "Stopping…",
                onComplete = onStop,
                loading = stoppingNow,
                enabled = !unlocking && !endingOnServer && foreground,
                onAccessibleActivate = { confirmStop = true },
                modifier = Modifier.padding(bottom = Spacing.md),
            )
        }
    }

    if (confirmEndOnServer) {
        ConfirmDialog(
            title = "End ride on server?",
            body = "Use this only if you walked away and ${ride.name} is already turned off. No Bluetooth lock command will be sent.",
            confirmLabel = "End on server",
            loading = endingOnServer,
            onConfirm = {
                confirmEndOnServer = false
                onEndOnServer()
            },
            onDismiss = { confirmEndOnServer = false },
        )
    }
    if (confirmStop) {
        ConfirmDialog(
            title = "End ride on ${ride.name}?",
            confirmLabel = "End ride",
            onConfirm = {
                confirmStop = false
                onStop()
            },
            onDismiss = { confirmStop = false },
        )
    }
    if (detailsOpen) {
        BatteryDetailsSheet(telemetry = telemetry, now = now, onClose = { detailsOpen = false })
    }
}

@Composable
private fun RideMetrics(telemetry: VehicleTelemetry) {
    val metrics = listOf(
        Triple("Est. range", telemetry.rangeKm?.let { "${it.roundToInt()}" }, "km"),
        Triple("This ride", telemetry.tripKm?.let { "%.1f".format(it) }, "km"),
        Triple("Odometer", telemetry.odometerKm?.let { groupThousands(it.roundToInt().toLong()) }, "km"),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(DogasurColors.Surface, androidx.compose.foundation.shape.RoundedCornerShape(Radii.md))
            .padding(vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        metrics.forEachIndexed { index, (label, value, unit) ->
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .padding(vertical = Spacing.xs)
                        .width(0.5.dp)
                        .height(48.dp)
                        .background(DogasurColors.Border),
                )
            }
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                DogasurText(text = label.uppercase(), size = Type.caption, color = DogasurColors.TextSecondary, weight = FontWeight.Bold, tracking = 0.8f, maxLines = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.Bottom) {
                    DogasurText(text = value ?: "—", size = Type.title, weight = FontWeight.Bold, tracking = -0.5f, tabular = true, maxLines = 1)
                    if (value != null) {
                        DogasurText(text = unit, size = Type.label, color = DogasurColors.TextSecondary)
                    }
                }
            }
        }
    }
}
