package com.anonymous.bleunlock.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.domain.models.BleDevice
import com.anonymous.bleunlock.domain.models.RideRecord
import com.anonymous.bleunlock.ui.BleAccessStatus
import com.anonymous.bleunlock.ui.Feedback
import com.anonymous.bleunlock.ui.components.BrandMark
import com.anonymous.bleunlock.ui.components.DialMode
import com.anonymous.bleunlock.ui.components.Dock
import com.anonymous.bleunlock.ui.components.DogasurButton
import com.anonymous.bleunlock.ui.components.DogasurNotice
import com.anonymous.bleunlock.ui.components.DogasurText
import com.anonymous.bleunlock.ui.components.IconButton
import com.anonymous.bleunlock.ui.components.LiveDot
import com.anonymous.bleunlock.ui.components.NoticeTone
import com.anonymous.bleunlock.ui.components.ScreenHeader
import com.anonymous.bleunlock.ui.components.SectionLabel
import com.anonymous.bleunlock.ui.components.SignalBars
import com.anonymous.bleunlock.ui.components.SignatureDial
import com.anonymous.bleunlock.ui.components.StatusPill
import com.anonymous.bleunlock.ui.components.PillTone
import com.anonymous.bleunlock.ui.components.pressable
import com.anonymous.bleunlock.ui.format.formatClock
import com.anonymous.bleunlock.ui.format.signalLabel
import com.anonymous.bleunlock.ui.format.signalLevel
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type

private fun dogeshName(device: BleDevice?): String {
    val name = device?.name?.trim()
    return if (!name.isNullOrEmpty()) name else "Dogasur"
}

/** The Nearby listening dial — the scan side of the signature instrument. */
@Composable
fun NearbyScreen(
    bluetoothStatus: BleAccessStatus,
    devices: List<BleDevice>,
    selectedId: String?,
    scanning: Boolean,
    scanGeneration: Int,
    nothingFound: Boolean,
    busyKey: String?,
    error: String?,
    notice: String?,
    previousRide: RideRecord?,
    endingPreviousRide: Boolean,
    onEndPreviousRide: (RideRecord) -> Unit,
    onScan: () -> Unit,
    onUnlock: (BleDevice) -> Unit,
    onSelect: (String) -> Unit,
    onAllow: () -> Unit,
    onOpenAccount: () -> Unit,
    reducedMotion: Boolean = false,
) {
    val bluetoothReady = bluetoothStatus == BleAccessStatus.READY
    val selected = devices.firstOrNull { it.id == selectedId }
    val actionBusy = busyKey != null
    val openBusy = selected != null && busyKey == "${selected.id}:unlock"
    val hasList = bluetoothReady && devices.isNotEmpty()

    val configuration = LocalConfiguration.current
    val radarSize = minOf(
        configuration.screenWidthDp - 96,
        (configuration.screenHeightDp * 0.34f).toInt(),
        280,
    ).dp

    val emptyTitle = when {
        !bluetoothReady -> when (bluetoothStatus) {
            BleAccessStatus.CHECKING -> "Checking Bluetooth"
            BleAccessStatus.OFF -> "Bluetooth is off"
            BleAccessStatus.UNSUPPORTED -> "Bluetooth is unavailable"
            BleAccessStatus.PERMISSION -> "Nearby devices needed"
            else -> "Bluetooth is blocked"
        }
        scanning -> "Looking nearby"
        nothingFound -> "Nothing nearby"
        else -> "Find a Dogasur"
    }
    val emptyBody = when {
        !bluetoothReady -> when (bluetoothStatus) {
            BleAccessStatus.CHECKING -> "Waiting for the radio."
            BleAccessStatus.OFF -> "Turn it on to look for a Dogasur."
            BleAccessStatus.UNSUPPORTED -> "This device does not support Bluetooth."
            BleAccessStatus.PERMISSION -> "Dogasur needs the Nearby devices permission to scan for locks."
            else -> "Bluetooth permission was denied. Allow it in Settings, then come back."
        }
        scanning -> "Stay close. Each Dogasur shows up the moment it is heard."
        nothingFound -> "Move closer to a Dogasur and scan again."
        else -> "Stand next to one, scan, then unlock to start your ride."
    }
    val scanLabel = when {
        scanning -> "Scanning nearby"
        nothingFound -> "Scan again"
        else -> "Scan nearby"
    }

    Column(modifier = Modifier.fillMaxSize().background(DogasurColors.Background)) {
        ScreenHeader(
            title = "Dogasur",
            leading = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(icon = Icons.Filled.Menu, label = "Open menu", onClick = onOpenAccount)
                    if (hasList) {
                        // M05: the first bike miniaturized the listening dial into the leading slot.
                        SignatureDial(
                            mode = DialMode.SCAN,
                            size = 44.dp,
                            scanning = scanning,
                            scanGeneration = 0,
                            charge = null,
                            arcColor = DogasurColors.Accent,
                            neutralized = false,
                            reducedMotion = reducedMotion,
                        ) {
                            BrandMark(size = 20.dp, reducedMotion = reducedMotion)
                        }
                    }
                }
            },
            trailing = {
                if (scanning) StatusPill(label = "Scanning", tone = PillTone.ACCENT, live = true)
            },
        )

        if (previousRide != null) {
            PreviousRideBanner(
                ride = previousRide,
                ending = endingPreviousRide,
                onEnd = { onEndPreviousRide(previousRide) },
            )
        }

        if (hasList) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.ms)) {
                        SectionLabel(
                            text = "Nearby · ${devices.size}",
                            trailing = {
                                DogasurText(
                                    text = if (selected != null) "Tap another to switch" else "Tap one to choose",
                                    size = Type.caption,
                                    color = DogasurColors.TextSecondary,
                                )
                            },
                        )
                        if (error != null) DogasurNotice(tone = NoticeTone.PROBLEM, text = error)
                        else if (notice != null) DogasurNotice(tone = NoticeTone.INFO, text = notice)
                    }
                }
                itemsIndexed(devices, key = { _, item -> item.id }) { _, item ->
                    DeviceCard(
                        device = item,
                        selected = item.id == selectedId,
                        enabled = !actionBusy,
                        onClick = { onSelect(item.id) },
                    )
                }
            }
            Dock {
                if (selected != null) {
                    DogasurButton(
                        label = if (openBusy) "Unlocking ${dogeshName(selected)}" else "Unlock ${dogeshName(selected)}",
                        icon = Icons.Filled.LockOpen,
                        onClick = { onUnlock(selected) },
                        loading = openBusy,
                        enabled = !actionBusy,
                        feedback = Feedback.COMMIT,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DogasurButton(
                        label = scanLabel,
                        icon = Icons.Filled.Refresh,
                        variant = com.anonymous.bleunlock.ui.components.ButtonVariant.GHOST,
                        size = com.anonymous.bleunlock.ui.components.ButtonSize.MD,
                        onClick = onScan,
                        loading = scanning,
                        enabled = !actionBusy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    DogasurButton(
                        label = scanLabel,
                        icon = Icons.Filled.Search,
                        onClick = onScan,
                        loading = scanning,
                        enabled = !actionBusy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(Spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                SignatureDial(
                    mode = DialMode.SCAN,
                    size = radarSize,
                    scanning = scanning,
                    scanGeneration = scanGeneration,
                    charge = null,
                    arcColor = DogasurColors.Accent,
                    neutralized = false,
                    reducedMotion = reducedMotion,
                ) {
                    BrandMark(size = radarSize * 0.26f, reducedMotion = reducedMotion)
                }
                Column(
                    modifier = Modifier.padding(top = Spacing.lg),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    DogasurText(text = emptyTitle, size = Type.title, weight = FontWeight.Bold, tracking = -0.5f, align = androidx.compose.ui.text.style.TextAlign.Center)
                    DogasurText(text = emptyBody, size = Type.body, color = DogasurColors.TextSecondary, align = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
            if (bluetoothStatus != BleAccessStatus.UNSUPPORTED) {
                Dock {
                    if (error != null) DogasurNotice(tone = NoticeTone.PROBLEM, text = error)
                    else if (notice != null) DogasurNotice(tone = NoticeTone.INFO, text = notice)
                    if (bluetoothReady) {
                        DogasurButton(
                            label = scanLabel,
                            icon = Icons.Filled.Search,
                            onClick = onScan,
                            loading = scanning,
                            enabled = !actionBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        DogasurButton(
                            label = when (bluetoothStatus) {
                                BleAccessStatus.DENIED -> "Open Settings"
                                BleAccessStatus.OFF -> "Turn on Bluetooth"
                                BleAccessStatus.PERMISSION -> "Allow nearby devices"
                                else -> "Allow Bluetooth"
                            },
                            icon = if (bluetoothStatus == BleAccessStatus.DENIED) Icons.Filled.Settings else Icons.Filled.Bluetooth,
                            onClick = onAllow,
                            loading = bluetoothStatus == BleAccessStatus.CHECKING,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceCard(
    device: BleDevice,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val name = dogeshName(device)
    val signal = signalLabel(device.rssi)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            .background(if (selected) DogasurColors.SurfaceRaised else DogasurColors.Surface)
            .border(1.dp, if (selected) DogasurColors.Accent else DogasurColors.Hairline, RoundedCornerShape(Radii.md))
            .alpha(if (enabled || selected) 1f else 0.5f)
            .pressable(
                scale = 0.98f,
                feedback = Feedback.SELECT,
                enabled = enabled,
                role = Role.RadioButton,
                label = "$name, $signal",
                onClick = onClick,
            )
            .padding(horizontal = Spacing.md, vertical = Spacing.ms),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(if (selected) DogasurColors.AccentSoft else DogasurColors.SurfaceHigh),
            contentAlignment = Alignment.Center,
        ) {
            SignalBars(level = signalLevel(device.rssi), color = if (selected) DogasurColors.Accent else DogasurColors.TextPrimary)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            DogasurText(text = name, size = Type.body, weight = FontWeight.SemiBold, tracking = 0.2f, maxLines = 1)
            DogasurText(text = signal, size = Type.label, color = DogasurColors.TextSecondary, maxLines = 1)
        }
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .border(2.dp, if (selected) DogasurColors.Accent else DogasurColors.TextTertiary, CircleShape)
                .background(if (selected) DogasurColors.Accent else androidx.compose.ui.graphics.Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                com.anonymous.bleunlock.ui.components.DogasurIcon(Icons.Filled.Check, DogasurColors.OnAccent, 14.dp)
            }
        }
    }
}

@Composable
private fun PreviousRideBanner(ride: RideRecord, ending: Boolean, onEnd: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg)
            .padding(bottom = Spacing.sm)
            .clip(RoundedCornerShape(Radii.md))
            .background(DogasurColors.WarningSoft)
            .border(0.5.dp, DogasurColors.Warning, RoundedCornerShape(Radii.md))
            .padding(start = Spacing.md, top = Spacing.sm, bottom = Spacing.sm)
            .padding(end = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.ms),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                LiveDot(color = DogasurColors.Warning, size = 8.dp)
                DogasurText(text = "Previous ride still open", size = Type.label, weight = FontWeight.Bold, maxLines = 1)
            }
            DogasurText(
                text = "${ride.deviceName} · Started ${formatClock(ride.startedAt)}",
                size = Type.caption,
                color = DogasurColors.TextSecondary,
                maxLines = 1,
            )
        }
        DogasurButton(
            label = "End ride",
            variant = com.anonymous.bleunlock.ui.components.ButtonVariant.DANGER_TONAL,
            size = com.anonymous.bleunlock.ui.components.ButtonSize.SM,
            onClick = onEnd,
            loading = ending,
            enabled = !ending,
        )
    }
}
