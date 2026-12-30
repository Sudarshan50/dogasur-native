package com.anonymous.bleunlock.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsBike
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anonymous.bleunlock.domain.models.PublicAccount
import com.anonymous.bleunlock.domain.models.Role
import com.anonymous.bleunlock.domain.models.Session
import com.anonymous.bleunlock.ui.components.BrandMark
import com.anonymous.bleunlock.ui.components.DogasurAvatar
import com.anonymous.bleunlock.ui.components.DogasurNotice
import com.anonymous.bleunlock.ui.components.DogasurText
import com.anonymous.bleunlock.ui.components.IconButton
import com.anonymous.bleunlock.ui.components.IconTone
import com.anonymous.bleunlock.ui.components.ListGroup
import com.anonymous.bleunlock.ui.components.ListRow
import com.anonymous.bleunlock.ui.components.LiveDot
import com.anonymous.bleunlock.ui.components.NoticeTone
import com.anonymous.bleunlock.ui.components.StatusPill
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Motion
import com.anonymous.bleunlock.ui.theme.Radii
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type
import kotlinx.coroutines.launch

enum class PortalPage { PORTAL, USERS, RIDES, FLEET, MY_RIDES }

/**
 * The account drawer: leading-edge min(360dp, .86w), a quiet index, sign-out
 * last (disabled while riding), subpages with a real back chain
 * (subpage → menu → ride), M17 drawer pull physics.
 */
@Composable
fun AccountDrawer(
    visible: Boolean,
    session: Session,
    accounts: List<PublicAccount>,
    signupsOpen: Boolean,
    busy: Boolean,
    rideActive: Boolean,
    error: String?,
    appVersion: String,
    state: AccountDrawerState,
    onClose: () -> Unit,
) {
    if (!visible) return

    val scope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val panelWidth = minOf(360f, configuration.screenWidthDp * 0.86f).dp
    val progress = remember { Animatable(0f) }
    val drag = remember { Animatable(0f) }
    var page by remember { mutableStateOf(PortalPage.PORTAL) }

    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(Motion.BASE_MS, easing = Motion.Entrance))
    }

    fun close() {
        scope.launch {
            progress.animateTo(0f, tween(Motion.FAST_MS, easing = Motion.Exit))
            page = PortalPage.PORTAL
            onClose()
        }
    }

    BackHandler(enabled = page != PortalPage.PORTAL) { page = PortalPage.PORTAL }
    BackHandler(enabled = page == PortalPage.PORTAL) { close() }

    val admin = session.role == Role.ADMIN

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .alpha(progress.value)
                .background(DogasurColors.Scrim)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { close() },
        )
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(panelWidth)
                .graphicsLayer { translationX = (progress.value - 1f) * panelWidth.value + drag.value }
                .clip(RoundedCornerShape(topEnd = Radii.lg, bottomEnd = Radii.lg))
                .background(DogasurColors.Background)
                .border(0.5.dp, DogasurColors.Border, RoundedCornerShape(topEnd = Radii.lg, bottomEnd = Radii.lg))
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        scope.launch { drag.snapTo((drag.value + delta).coerceAtMost(0f)) }
                    },
                    onDragStopped = { velocity ->
                        scope.launch {
                            if (velocity < -800f || drag.value < -80f) {
                                close()
                            } else {
                                drag.animateTo(0f, Motion.panelSpring())
                            }
                        }
                    },
                )
                .statusBarsPadding(),
        ) {
            when (page) {
                PortalPage.PORTAL -> PortalMenu(
                    session = session,
                    admin = admin,
                    accounts = accounts,
                    signupsOpen = signupsOpen,
                    busy = busy,
                    rideActive = rideActive,
                    error = error,
                    appVersion = appVersion,
                    state = state,
                    onClose = { close() },
                    onOpen = { page = it },
                )
                PortalPage.USERS -> UsersPage(
                    accounts = accounts,
                    signupsOpen = signupsOpen,
                    busy = busy,
                    error = error,
                    onBack = { page = PortalPage.PORTAL },
                    onRefresh = { state.refreshAccounts() },
                    onSignups = { state.setSignupsOpen(it) },
                    onBan = { id, banned -> state.setBanned(id, banned) },
                    onDelete = { state.deleteAccount(it) },
                )
                PortalPage.RIDES -> RidesPage(
                    title = "Rides",
                    controller = state.adminRides,
                    onBack = { page = PortalPage.PORTAL },
                    onEndRide = { ride -> state.endAdminRide(ride) },
                    endRideLabel = "End ride",
                )
                PortalPage.MY_RIDES -> RidesPage(
                    title = "My rides",
                    controller = state.myRides,
                    onBack = { page = PortalPage.PORTAL },
                    onEndRide = { ride -> state.endOwnRide(ride) },
                    endRideLabel = "End on server",
                )
                PortalPage.FLEET -> FleetScreen(
                    state = state,
                    onBack = { page = PortalPage.PORTAL },
                )
            }
        }
    }
}

/** The state bundle the drawer and its pages need (keeps the composable signatures lean). */
class AccountDrawerState(
    val myRides: com.anonymous.bleunlock.ui.RideLogController,
    val adminRides: com.anonymous.bleunlock.ui.RideLogController,
    val fleet: com.anonymous.bleunlock.ui.FleetController,
    val bluetoothReady: Boolean,
    val sharingLogs: Boolean,
    val refreshAccounts: () -> Unit,
    val setSignupsOpen: (Boolean) -> Unit,
    val setBanned: (String, Boolean) -> Unit,
    val deleteAccount: (String) -> Unit,
    val endAdminRide: (com.anonymous.bleunlock.domain.models.RideRecord) -> Unit,
    val endOwnRide: (com.anonymous.bleunlock.domain.models.RideRecord) -> Unit,
    val onShareLogs: () -> Unit,
    val onSignOut: () -> Unit,
    val onAllowBluetooth: () -> Unit,
)

@Composable
private fun PortalMenu(
    session: Session,
    admin: Boolean,
    accounts: List<PublicAccount>,
    signupsOpen: Boolean,
    busy: Boolean,
    rideActive: Boolean,
    error: String?,
    appVersion: String,
    state: AccountDrawerState,
    onClose: () -> Unit,
    onOpen: (PortalPage) -> Unit,
) {
    val adminLog by state.adminRides.log.collectAsState()
    val myLog by state.myRides.log.collectAsState()
    val fleetBikes by state.fleet.bikes.collectAsState()
    val fleetScanning by state.fleet.scanning.collectAsState()

    val riders = accounts.filter { it.role == Role.USER }
    val banned = riders.count { it.banned }
    val usersMeta = "${riders.size} rider${if (riders.size == 1) "" else "s"}${if (banned > 0) " · $banned banned" else ""}"
    val ridingNow = adminLog?.active?.size
    val ridesMeta = when {
        ridingNow == null -> "Live and past rides"
        ridingNow == 0 -> "No one riding now"
        else -> "$ridingNow riding now"
    }
    val myActive = myLog?.active?.size ?: 0
    val myTotal = myActive + (myLog?.history?.size ?: 0)
    val myRidesMeta = when {
        myActive > 0 -> "Riding now"
        myTotal > 0 -> "$myTotal ride${if (myTotal == 1) "" else "s"}"
        else -> "Your rides, past and present"
    }
    val fleetMeta = when {
        state.fleet.blocked -> "Stop your ride first"
        fleetBikes.isNotEmpty() -> "${fleetBikes.count { it.inRange }} nearby"
        fleetScanning -> "Looking nearby"
        else -> "Unlock and lock nearby"
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(Spacing.ms),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandMark(size = 36.dp)
            DogasurText(text = "Dogasur", size = Type.body, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconButton(icon = Icons.Filled.Close, label = "Close menu", onClick = onClose)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radii.md))
                    .background(DogasurColors.Surface)
                    .border(0.5.dp, DogasurColors.Hairline, RoundedCornerShape(Radii.md))
                    .padding(Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.ms),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DogasurAvatar(name = session.name, size = 52.dp)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    DogasurText(text = session.name, size = Type.heading, weight = FontWeight.Bold, tracking = -0.3f, maxLines = 1)
                    DogasurText(text = session.id, size = Type.label, color = DogasurColors.TextSecondary, maxLines = 1)
                }
                StatusPill(label = if (admin) "Admin" else "Rider")
            }

            if (error != null) {
                DogasurNotice(tone = NoticeTone.PROBLEM, text = error)
            }

            ListGroup {
                ListRow(
                    title = "My rides",
                    subtitle = myRidesMeta,
                    icon = Icons.Filled.DirectionsBike,
                    iconTone = if (myActive > 0) IconTone.ACCENT else IconTone.NEUTRAL,
                    trailing = { if (myActive > 0) LiveDot() },
                    chevron = true,
                    onClick = { onOpen(PortalPage.MY_RIDES) },
                )
            }

            if (admin) {
                ListGroup(title = "Admin") {
                    ListRow(title = "Users", subtitle = usersMeta, icon = Icons.Filled.Group, chevron = true, onClick = { onOpen(PortalPage.USERS) })
                    HairlineSeparator()
                    ListRow(
                        title = "Rides",
                        subtitle = ridesMeta,
                        icon = Icons.Filled.History,
                        iconTone = if ((ridingNow ?: 0) > 0) IconTone.ACCENT else IconTone.NEUTRAL,
                        trailing = { if ((ridingNow ?: 0) > 0) LiveDot() },
                        chevron = true,
                        onClick = { onOpen(PortalPage.RIDES) },
                    )
                    HairlineSeparator()
                    ListRow(title = "Fleet", subtitle = fleetMeta, icon = Icons.Filled.Radio, chevron = true, onClick = { onOpen(PortalPage.FLEET) })
                    HairlineSeparator()
                    ListRow(
                        title = "New accounts",
                        subtitle = if (signupsOpen) "Open to anyone" else "Closed",
                        icon = Icons.Filled.PersonAdd,
                        enabled = !busy,
                        onClick = { state.setSignupsOpen(!signupsOpen) },
                    )
                }
            }

            ListGroup(title = "Support") {
                ListRow(
                    title = "Share logs",
                    subtitle = "Send the Bluetooth log to support",
                    icon = Icons.Filled.Share,
                    loading = state.sharingLogs,
                    onClick = { state.onShareLogs() },
                )
            }

            Column(
                modifier = Modifier.padding(top = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.ms),
            ) {
                ListGroup {
                    ListRow(
                        title = "Sign out",
                        subtitle = if (rideActive) "Stop the ride before signing out" else null,
                        icon = Icons.AutoMirrored.Filled.Logout,
                        destructive = true,
                        enabled = !busy && !rideActive,
                        onClick = { state.onSignOut() },
                    )
                }
                DogasurText(
                    text = "Dogasur v$appVersion · Stable",
                    size = Type.caption,
                    color = DogasurColors.TextTertiary,
                    tabular = true,
                    align = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
fun HairlineSeparator() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Spacing.md + 32.dp + Spacing.ms)
            .height(0.5.dp)
            .background(DogasurColors.Border),
    )
}
