package com.anonymous.bleunlock.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.domain.models.PublicAccount
import com.anonymous.bleunlock.domain.models.Role
import com.anonymous.bleunlock.ui.FleetController
import com.anonymous.bleunlock.ui.RideLogController
import com.anonymous.bleunlock.ui.components.ButtonSize
import com.anonymous.bleunlock.ui.components.ButtonVariant
import com.anonymous.bleunlock.ui.components.ConfirmDialog
import com.anonymous.bleunlock.ui.components.DogasurAvatar
import com.anonymous.bleunlock.ui.components.DogasurButton
import com.anonymous.bleunlock.ui.components.DogasurNotice
import com.anonymous.bleunlock.ui.components.DogasurText
import com.anonymous.bleunlock.ui.components.IconButton
import com.anonymous.bleunlock.ui.components.ListGroup
import com.anonymous.bleunlock.ui.components.ListRow
import com.anonymous.bleunlock.ui.components.MiniSpinner
import com.anonymous.bleunlock.ui.components.NoticeTone
import com.anonymous.bleunlock.ui.components.PillTone
import com.anonymous.bleunlock.ui.components.ScreenHeader
import com.anonymous.bleunlock.ui.components.SearchField
import com.anonymous.bleunlock.ui.components.Segment
import com.anonymous.bleunlock.ui.components.SegmentedControl
import com.anonymous.bleunlock.ui.components.StatusPill
import com.anonymous.bleunlock.ui.components.pressable
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type

private const val SEARCH_AFTER = 5

@Composable
fun UsersPage(
    accounts: List<PublicAccount>,
    signupsOpen: Boolean,
    busy: Boolean,
    error: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSignups: (Boolean) -> Unit,
    onBan: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
) {
    var filter by remember { mutableStateOf("all") }
    var query by remember { mutableStateOf("") }
    var banCandidate by remember { mutableStateOf<PublicAccount?>(null) }
    var deleteCandidate by remember { mutableStateOf<PublicAccount?>(null) }

    val riders = accounts.filter { it.role == Role.USER }
    val bannedCount = riders.count { it.banned }
    val activeCount = riders.size - bannedCount
    val needle = query.trim().lowercase()
    val shown = riders
        .filter { when (filter) { "banned" -> it.banned; "active" -> !it.banned; else -> true } }
        .filter { needle.isEmpty() || it.name.lowercase().contains(needle) || it.id.lowercase().contains(needle) }
        .sortedBy { it.name.lowercase() }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenHeader(
            large = true,
            title = "Users",
            leading = { IconButton(icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft, label = "Back", onClick = onBack) },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            if (error != null) DogasurNotice(tone = NoticeTone.PROBLEM, text = error)
            ListGroup {
                ListRow(
                    title = "New accounts",
                    subtitle = if (signupsOpen) "Open to anyone" else "Closed",
                    icon = Icons.Filled.PersonAdd,
                    enabled = !busy,
                    onClick = { onSignups(!signupsOpen) },
                )
            }
            if (riders.isNotEmpty()) {
                SegmentedControl(
                    segments = listOf(
                        Segment("all", "All ${riders.size}"),
                        Segment("active", "Active $activeCount"),
                        Segment("banned", "Banned $bannedCount"),
                    ),
                    selected = filter,
                    onSelect = { filter = it },
                )
            }
            if (riders.size > SEARCH_AFTER) {
                SearchField(value = query, onValueChange = { query = it }, placeholder = "Search name or id", label = "Search users")
            }
            if (shown.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xxl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    Box(
                        modifier = Modifier.size(64.dp).clip(CircleShape).background(DogasurColors.SurfaceRaised),
                        contentAlignment = Alignment.Center,
                    ) {
                        com.anonymous.bleunlock.ui.components.DogasurIcon(Icons.Filled.Group, DogasurColors.TextSecondary, 28.dp)
                    }
                    DogasurText(
                        text = when {
                            riders.isEmpty() -> "No riders yet"
                            needle.isNotEmpty() -> "No one matches that"
                            filter == "banned" -> "No banned riders"
                            else -> "No active riders"
                        },
                        size = Type.heading,
                        weight = FontWeight.Bold,
                    )
                    DogasurText(
                        text = when {
                            riders.isNotEmpty() -> "Try another filter."
                            signupsOpen -> "Riders show up here once they create an id."
                            else -> "Turn on new accounts when you want people to join."
                        },
                        size = Type.body,
                        color = DogasurColors.TextSecondary,
                        align = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            } else {
                ListGroup {
                    shown.forEachIndexed { index, account ->
                        if (index > 0) HairlineSeparator()
                        Column {
                            ListRow(
                                title = account.name,
                                subtitle = account.id,
                                trailing = {
                                    if (account.banned) StatusPill(label = "Banned", tone = PillTone.DANGER)
                                },
                            )
                            Row(
                                modifier = Modifier.padding(horizontal = Spacing.md).padding(bottom = Spacing.md),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                            ) {
                                DogasurButton(
                                    label = if (account.banned) "Unban" else "Ban",
                                    icon = if (account.banned) Icons.Filled.VerifiedUser else Icons.Filled.Block,
                                    variant = ButtonVariant.TONAL,
                                    size = ButtonSize.SM,
                                    enabled = !busy,
                                    onClick = {
                                        if (account.banned) onBan(account.id, false) else banCandidate = account
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                DogasurButton(
                                    label = "Delete",
                                    icon = Icons.Filled.Delete,
                                    variant = ButtonVariant.DANGER_TONAL,
                                    size = ButtonSize.SM,
                                    enabled = !busy,
                                    onClick = { deleteCandidate = account },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    banCandidate?.let { account ->
        ConfirmDialog(
            title = "Ban ${account.name}?",
            body = "They can no longer sign in or ride.",
            confirmLabel = "Ban",
            onConfirm = {
                banCandidate = null
                onBan(account.id, true)
            },
            onDismiss = { banCandidate = null },
        )
    }
    deleteCandidate?.let { account ->
        ConfirmDialog(
            title = "Delete ${account.name}?",
            body = "This id and its sign-ins are removed permanently.",
            confirmLabel = "Delete",
            onConfirm = {
                deleteCandidate = null
                onDelete(account.id)
            },
            onDismiss = { deleteCandidate = null },
        )
    }
}

// ------------------------------------------------------------------ rides page

@Composable
fun RidesPage(
    title: String,
    controller: RideLogController,
    onBack: () -> Unit,
    onEndRide: (com.anonymous.bleunlock.domain.models.RideRecord) -> Unit,
    endRideLabel: String,
) {
    val log by controller.log.collectAsState()
    val clockOffsetMs by controller.clockOffsetMs.collectAsState()
    val error by controller.error.collectAsState()
    val loading by controller.loading.collectAsState()
    var query by remember { mutableStateOf("") }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var endCandidate by remember { mutableStateOf<com.anonymous.bleunlock.domain.models.RideRecord?>(null) }
    val serverNow = now + clockOffsetMs

    androidx.compose.runtime.LaunchedEffect(log?.active?.size) {
        if ((log?.active?.size ?: 0) > 0) {
            while (true) {
                kotlinx.coroutines.delay(1_000)
                now = System.currentTimeMillis()
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { controller.refresh() }

    val needle = query.trim().lowercase()
    fun matches(ride: com.anonymous.bleunlock.domain.models.RideRecord): Boolean =
        needle.isEmpty() ||
            ride.riderName.lowercase().contains(needle) ||
            ride.riderId.lowercase().contains(needle) ||
            ride.deviceName.lowercase().contains(needle)

    val total = (log?.active?.size ?: 0) + (log?.history?.size ?: 0)
    val sum = log?.let { com.anonymous.bleunlock.ui.format.totals(it, serverNow) }
    val active = log?.active?.filter { matches(it) } ?: emptyList()
    val days = log?.let { com.anonymous.bleunlock.ui.format.groupByDay(it.history.filter { ride -> matches(ride) }, serverNow) } ?: emptyList()

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenHeader(
            large = true,
            title = title,
            subtitle = if (sum != null && total > 0) null else "Who rode, when, and for how long",
            leading = { IconButton(icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft, label = "Back", onClick = onBack) },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            if (error != null) DogasurNotice(tone = NoticeTone.PROBLEM, title = "Couldn't load rides", text = error ?: "")

            if (log == null && error == null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xxl),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    MiniSpinner(color = DogasurColors.Accent)
                }
            }

            if (log != null && total == 0) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xxl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    DogasurText(text = "No rides yet", size = Type.heading, weight = FontWeight.Bold)
                    DogasurText(
                        text = "Rides show up here as soon as someone unlocks a Dogasur.",
                        size = Type.body,
                        color = DogasurColors.TextSecondary,
                        align = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }

            if (sum != null && total > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    RideTile(value = "${sum.riding}", label = "Riding now", live = sum.riding > 0, modifier = Modifier.weight(1f))
                    RideTile(value = "${sum.ridesToday}", label = "Rides today", modifier = Modifier.weight(1f))
                    RideTile(
                        value = if (sum.timeTodayMs > 0) com.anonymous.bleunlock.ui.format.formatDuration(sum.timeTodayMs) else "0m",
                        label = "Time today",
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (log != null && total > SEARCH_AFTER) {
                SearchField(value = query, onValueChange = { query = it }, placeholder = "Search rider or Dogasur", label = "Search rides")
            }

            if (log != null && total > 0) {
                ListGroup(title = "Riding now", trailing = { if (active.isNotEmpty()) DogasurText(text = "${active.size}", size = Type.caption, color = DogasurColors.TextSecondary, weight = FontWeight.Bold, tabular = true) }) {
                    if (active.isEmpty()) {
                        DogasurText(
                            text = if (needle.isEmpty()) "No one is riding right now." else "No one riding matches that.",
                            size = Type.label,
                            color = DogasurColors.TextSecondary,
                            modifier = Modifier.padding(Spacing.md),
                        )
                    }
                    active.forEachIndexed { index, ride ->
                        if (index > 0) HairlineSeparator()
                        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.ms)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.ms), verticalAlignment = Alignment.CenterVertically) {
                                Box {
                                    DogasurAvatar(name = ride.riderName, size = 44.dp)
                                    Box(modifier = Modifier.align(Alignment.BottomEnd)) {
                                        com.anonymous.bleunlock.ui.components.LiveDot(size = 8.dp)
                                    }
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    DogasurText(text = ride.riderName, size = Type.body, weight = FontWeight.SemiBold, maxLines = 1)
                                    DogasurText(text = ride.deviceName, size = Type.label, color = DogasurColors.TextSecondary, maxLines = 1)
                                }
                                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    DogasurText(text = com.anonymous.bleunlock.ui.format.formatElapsed(com.anonymous.bleunlock.ui.format.rideMs(ride, serverNow)), size = Type.body, weight = FontWeight.Bold, tabular = true)
                                    DogasurText(text = "since ${com.anonymous.bleunlock.ui.format.formatClock(ride.startedAt)}", size = Type.label, color = DogasurColors.TextSecondary)
                                }
                            }
                            DogasurButton(
                                label = endRideLabel,
                                variant = ButtonVariant.DANGER_TONAL,
                                size = ButtonSize.SM,
                                feedback = com.anonymous.bleunlock.ui.Feedback.WARNING,
                                onClick = { endCandidate = ride },
                                modifier = Modifier.align(Alignment.End),
                            )
                        }
                    }
                }

                days.forEach { day ->
                    ListGroup(
                        title = day.label,
                        trailing = {
                            DogasurText(
                                text = "${day.rides.size} ${if (day.rides.size == 1) "ride" else "rides"} · ${com.anonymous.bleunlock.ui.format.formatDuration(day.totalMs)}",
                                size = Type.caption,
                                color = DogasurColors.TextSecondary,
                                weight = FontWeight.Bold,
                                tabular = true,
                            )
                        },
                    ) {
                        day.rides.forEachIndexed { index, ride ->
                            if (index > 0) HairlineSeparator()
                            Row(
                                modifier = Modifier.padding(Spacing.md),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.ms),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                DogasurAvatar(name = ride.riderName, size = 40.dp)
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    DogasurText(text = ride.riderName, size = Type.body, weight = FontWeight.SemiBold, maxLines = 1)
                                    DogasurText(
                                        text = "${com.anonymous.bleunlock.ui.format.formatClock(ride.startedAt)} – ${ride.endedAt?.let { com.anonymous.bleunlock.ui.format.formatClock(it) } ?: ""} · ${ride.deviceName}",
                                        size = Type.label,
                                        color = DogasurColors.TextSecondary,
                                        maxLines = 1,
                                    )
                                }
                                DogasurText(
                                    text = com.anonymous.bleunlock.ui.format.formatDuration(com.anonymous.bleunlock.ui.format.rideMs(ride, serverNow)),
                                    size = Type.body,
                                    weight = FontWeight.SemiBold,
                                    tabular = true,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    endCandidate?.let { ride ->
        ConfirmDialog(
            title = if (endRideLabel == "End ride") "End this ride?" else "End ride on server?",
            body = if (endRideLabel == "End ride") {
                "${ride.riderName} on ${ride.deviceName} is still going. This stops it and closes the ride."
            } else {
                "${ride.deviceName} is still open on the server. Use this only if you are away from the Dogasur and it is already turned off. No Bluetooth lock command will be sent."
            },
            confirmLabel = endRideLabel,
            onConfirm = {
                endCandidate = null
                onEndRide(ride)
            },
            onDismiss = { endCandidate = null },
        )
    }
}

@Composable
private fun RideTile(value: String, label: String, modifier: Modifier = Modifier, live: Boolean = false) {
    Column(
        modifier = modifier
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(com.anonymous.bleunlock.ui.theme.Radii.md))
            .background(if (live) DogasurColors.AccentSoft else DogasurColors.Surface)
            .padding(Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        DogasurText(text = value, size = Type.title, weight = FontWeight.Bold, tracking = -0.5f, tabular = true, color = if (live) DogasurColors.Accent else DogasurColors.TextPrimary, maxLines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            if (live) com.anonymous.bleunlock.ui.components.LiveDot(size = 6.dp)
            DogasurText(text = label, size = Type.label, color = DogasurColors.TextSecondary, weight = FontWeight.Medium, maxLines = 1)
        }
    }
}

// ------------------------------------------------------------------ fleet screen

@Composable
fun FleetScreen(
    state: com.anonymous.bleunlock.ui.screens.AccountDrawerState,
    onBack: () -> Unit,
) {
    val fleet = state.fleet
    val bikes by fleet.bikes.collectAsState()
    val scanning by fleet.scanning.collectAsState()
    val acting by fleet.acting.collectAsState()
    val actingId by fleet.actingId.collectAsState()
    val status by fleet.status.collectAsState()
    val error by fleet.error.collectAsState()
    var confirmLockAll by remember { mutableStateOf(false) }
    var confirmUnlockAll by remember { mutableStateOf(false) }
    var confirmLockInUse by remember { mutableStateOf<com.anonymous.bleunlock.ui.FleetBike?>(null) }

    val ready = state.bluetoothReady && !fleet.blocked
    val inUse = bikes.filter { it.inUse && it.inRange }
    val free = bikes.filter { !it.inUse && it.inRange }
    val away = bikes.filter { !it.inRange }
    val nearby = inUse.size + free.size
    val subtitle = when {
        fleet.blocked -> "Stop your ride first"
        !state.bluetoothReady -> "Bluetooth is not ready"
        nearby > 0 -> "$nearby nearby · ${inUse.size + away.size} riding"
        scanning -> null
        else -> "Unlock and lock what is around you"
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenHeader(
            large = true,
            title = "Fleet",
            subtitle = subtitle,
            leading = { IconButton(icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft, label = "Back", onClick = onBack) },
            trailing = {
                if (scanning && !acting) StatusPill(label = "Scanning", tone = PillTone.ACCENT, live = true)
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            if (fleet.blocked) {
                DogasurNotice(tone = NoticeTone.WARNING, title = "A ride is open on this phone", text = "Stop it before unlocking or locking other bikes.")
            }
            if (error != null) DogasurNotice(tone = NoticeTone.PROBLEM, text = error ?: "")
            if (status != null) DogasurNotice(tone = NoticeTone.INFO, text = status ?: "")

            if (ready && bikes.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    com.anonymous.bleunlock.ui.components.SignatureDial(
                        mode = com.anonymous.bleunlock.ui.components.DialMode.SCAN,
                        size = 200.dp,
                        scanning = scanning,
                        scanGeneration = if (scanning) 1 else 0,
                        charge = null,
                        arcColor = DogasurColors.Accent,
                        neutralized = false,
                        reducedMotion = false,
                    ) {
                        Box(
                            modifier = Modifier.size(64.dp).clip(CircleShape).background(DogasurColors.SurfaceRaised),
                            contentAlignment = Alignment.Center,
                        ) {
                            com.anonymous.bleunlock.ui.components.DogasurIcon(
                                Icons.Filled.Group,
                                if (scanning) DogasurColors.Accent else DogasurColors.TextSecondary,
                                28.dp,
                            )
                        }
                    }
                    DogasurText(
                        text = if (scanning) "Looking nearby" else "No Dogasur nearby",
                        size = Type.heading,
                        weight = FontWeight.Bold,
                        modifier = Modifier.padding(top = Spacing.md),
                    )
                    DogasurText(
                        text = if (scanning) "Bikes show up here the moment they are heard." else "Move closer, then they appear on their own.",
                        size = Type.body,
                        color = DogasurColors.TextSecondary,
                        align = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }

            if (bikes.isNotEmpty()) {
                FleetSection(title = "Riding", bikes = inUse, emptyText = "No rider's bike is in range.", acting = acting, actingId = actingId, onUnlock = { fleet.unlock(it) }, onLock = { id -> confirmLockInUse = bikes.firstOrNull { bike -> bike.id == id } })
                FleetSection(title = "Nearby", bikes = free, emptyText = if (scanning) "Still looking for a free bike." else "No free bike in range.", acting = acting, actingId = actingId, onUnlock = { fleet.unlock(it) }, onLock = { fleet.lock(it) })
                if (away.isNotEmpty()) {
                    FleetSection(title = "Not in range", bikes = away, emptyText = "", acting = true, actingId = null, onUnlock = null, onLock = null)
                }
            }
        }

        if (ready && nearby > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DogasurColors.Background)
                    .padding(horizontal = Spacing.lg, vertical = Spacing.ms),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                DogasurButton(
                    label = "Lock all $nearby",
                    variant = ButtonVariant.DANGER_TONAL,
                    size = ButtonSize.MD,
                    onClick = { confirmLockAll = true },
                    enabled = !acting,
                    modifier = Modifier.weight(1f),
                )
                DogasurButton(
                    label = "Unlock all $nearby",
                    size = ButtonSize.MD,
                    onClick = { confirmUnlockAll = true },
                    enabled = !acting,
                    feedback = com.anonymous.bleunlock.ui.Feedback.COMMIT,
                    modifier = Modifier.weight(1.6f),
                )
            }
        }
    }

    if (confirmLockAll) {
        ConfirmDialog(
            title = "Lock all $nearby nearby?",
            body = when (inUse.size) {
                0 -> null
                1 -> "This ends 1 rider's ride."
                else -> "This ends ${inUse.size} riders' rides."
            },
            confirmLabel = "Lock all",
            onConfirm = {
                confirmLockAll = false
                fleet.lockAll()
            },
            onDismiss = { confirmLockAll = false },
        )
    }
    if (confirmUnlockAll) {
        ConfirmDialog(
            title = "Unlock all $nearby nearby?",
            body = "Anyone nearby can ride them.",
            confirmLabel = "Unlock all",
            destructive = false,
            onConfirm = {
                confirmUnlockAll = false
                fleet.unlockAll()
            },
            onDismiss = { confirmUnlockAll = false },
        )
    }
    confirmLockInUse?.let { bike ->
        ConfirmDialog(
            title = "Lock ${bike.title}'s Dogasur?",
            body = "This ends their ride.",
            confirmLabel = "Lock",
            onConfirm = {
                confirmLockInUse = null
                fleet.lock(bike.id)
            },
            onDismiss = { confirmLockInUse = null },
        )
    }
}

@Composable
private fun FleetSection(
    title: String,
    bikes: List<com.anonymous.bleunlock.ui.FleetBike>,
    emptyText: String,
    acting: Boolean,
    actingId: String?,
    onUnlock: ((String) -> Unit)?,
    onLock: ((String) -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        com.anonymous.bleunlock.ui.components.SectionLabel(
            text = title,
            trailing = { if (bikes.isNotEmpty()) DogasurText(text = "${bikes.size}", size = Type.caption, color = DogasurColors.TextSecondary, weight = FontWeight.Bold, tabular = true) },
        )
        if (bikes.isEmpty()) {
            if (emptyText.isNotEmpty()) {
                DogasurText(text = emptyText, size = Type.label, color = DogasurColors.TextSecondary, modifier = Modifier.padding(horizontal = Spacing.xs))
            }
        } else {
            ListGroup {
                bikes.forEachIndexed { index, bike ->
                    if (index > 0) HairlineSeparator()
                    Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.ms)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.ms), verticalAlignment = Alignment.CenterVertically) {
                            Box(modifier = Modifier.alphaIf(!bike.inRange, 0.55f)) {
                                if (bike.inUse) {
                                    DogasurAvatar(name = bike.title, size = 44.dp)
                                } else {
                                    Box(
                                        modifier = Modifier.size(44.dp).clip(CircleShape).background(DogasurColors.SurfaceHigh),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        com.anonymous.bleunlock.ui.components.SignalBars(level = com.anonymous.bleunlock.ui.format.signalLevel(bike.rssi))
                                    }
                                }
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                DogasurText(text = bike.title, size = Type.body, weight = FontWeight.SemiBold, maxLines = 1)
                                DogasurText(text = bike.detail, size = Type.label, color = DogasurColors.TextSecondary, maxLines = 1)
                            }
                            when {
                                bike.outcome != null -> StatusPill(
                                    label = bike.outcome,
                                    tone = if (bike.outcome == "Unlocked" || bike.outcome == "Locked") PillTone.ACCENT else PillTone.DANGER,
                                )
                                actingId == bike.id -> MiniSpinner(color = DogasurColors.Accent)
                            }
                        }
                        if (bike.inRange && onUnlock != null && onLock != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
                            ) {
                                DogasurButton(
                                    label = "Unlock",
                                    variant = ButtonVariant.TONAL,
                                    size = ButtonSize.SM,
                                    onClick = { onUnlock(bike.id) },
                                    enabled = !acting,
                                )
                                DogasurButton(
                                    label = "Lock",
                                    variant = ButtonVariant.TONAL,
                                    size = ButtonSize.SM,
                                    onClick = { onLock(bike.id) },
                                    enabled = !acting,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.alphaIf(condition: Boolean, alpha: Float): Modifier =
    if (condition) this.then(Modifier.alpha(alpha)) else this
