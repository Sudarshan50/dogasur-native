package com.anonymous.bleunlock

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.anonymous.bleunlock.domain.models.Role
import com.anonymous.bleunlock.ui.BleAccessStatus
import com.anonymous.bleunlock.ui.MainViewModel
import com.anonymous.bleunlock.ui.components.ConfirmDialog
import com.anonymous.bleunlock.ui.components.ShareLogsSheet
import com.anonymous.bleunlock.ui.screens.AccountDrawer
import com.anonymous.bleunlock.ui.screens.AccountDrawerState
import com.anonymous.bleunlock.ui.screens.AuthScreen
import com.anonymous.bleunlock.ui.screens.BootScreen
import com.anonymous.bleunlock.ui.screens.NearbyScreen
import com.anonymous.bleunlock.ui.screens.RideScreen
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Motion

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val rationale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            shouldShowRequestPermissionRationale(android.Manifest.permission.BLUETOOTH_SCAN)
        } else {
            shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
        viewModel.onPermissionsResult(rationale)
    }
    private val bluetoothLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshBleStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
        setContent {
            DogasurRoot(viewModel)
        }
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.setAppActive(true)
                Lifecycle.Event.ON_STOP -> viewModel.setAppActive(false)
                else -> Unit
            }
        })
        handleIntent(intent)

        lifecycleScope.launch {
            viewModel.permissionRequests.collect { permissions -> permissionLauncher.launch(permissions) }
        }
        lifecycleScope.launch {
            viewModel.bluetoothEnableRequests.collect {
                bluetoothLauncher.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }
        }
        lifecycleScope.launch {
            viewModel.settingsRequests.collect {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent?.data?.let { viewModel.handleDeepLink(it) }
    }
}

private enum class Stage { BOOT, AUTH, NEARBY, RIDE }

@Composable
fun DogasurRoot(viewModel: MainViewModel) {
    val authReady by viewModel.authReady.collectAsState()
    val authSnapshot by viewModel.authSnapshot.collectAsState()
    val authBusy by viewModel.authBusy.collectAsState()
    val authError by viewModel.authError.collectAsState()
    val authUnreadable by viewModel.authUnreadable.collectAsState()
    val bleStatus by viewModel.bleStatus.collectAsState()
    val devices by viewModel.devices.collectAsState()
    val selectedId by viewModel.selectedId.collectAsState()
    val scanning by viewModel.scanning.collectAsState()
    val scanGeneration by viewModel.scanGeneration.collectAsState()
    val nothingFound by viewModel.nothingFound.collectAsState()
    val busyKey by viewModel.busyKey.collectAsState()
    val error by viewModel.error.collectAsState()
    val engineNotice by viewModel.engineNotice.collectAsState()
    val previousRide by viewModel.previousRide.collectAsState()
    val endingPreviousRide by viewModel.endingPreviousRide.collectAsState()
    val ride by viewModel.ride.collectAsState()
    val telemetry by viewModel.telemetry.collectAsState()
    val linkLive by viewModel.linkLive.collectAsState()
    val reconnecting by viewModel.reconnecting.collectAsState()
    val engineState by viewModel.engineState.collectAsState()
    val stopPending by viewModel.stopPending.collectAsState()
    val actionableError by viewModel.actionableError.collectAsState()
    val endConfirm by viewModel.endConfirm.collectAsState()
    val panelOpen by viewModel.panelOpen.collectAsState()
    val sharingLogs by viewModel.sharingLogs.collectAsState()
    val foreground by viewModel.foreground.collectAsState()
    var shareGate by remember { mutableStateOf(false) }

    val reducedMotion = remember {
        Settings.Global.getFloat(
            viewModel.getApplication<android.app.Application>().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }

    val snapshot = if (authReady) authSnapshot else null
    val session = snapshot?.session
    val stage = when {
        snapshot == null || authUnreadable -> Stage.BOOT
        session == null -> Stage.AUTH
        ride != null -> Stage.RIDE
        else -> Stage.NEARBY
    }

    // Ask for Bluetooth as soon as the home stage is on screen (the system dialog is the permission UI).
    LaunchedEffect(stage) {
        if (stage == Stage.NEARBY && bleStatus == BleAccessStatus.PERMISSION) {
            viewModel.allowBluetooth()
        }
    }
    LaunchedEffect(panelOpen, busyKey, scanning, bleStatus, ride) {
        viewModel.configureFleet()
    }

    Box(modifier = Modifier.fillMaxSize().background(DogasurColors.Background).statusBarsPadding()) {
        Crossfade(
            targetState = stage,
            animationSpec = tween(if (reducedMotion) Motion.REDUCED_MS else Motion.BASE_MS, easing = Motion.Entrance),
            label = "stage",
        ) { current ->
            when (current) {
                Stage.BOOT -> BootScreen(
                    problem = if (authUnreadable) authError ?: "Could not reach Dogasur. Check your connection." else null,
                    busy = authBusy,
                    onRetry = { viewModel.retryAuth() },
                    reducedMotion = reducedMotion,
                )
                Stage.AUTH -> AuthScreen(
                    signupsOpen = snapshot?.signupsOpen ?: false,
                    busy = authBusy,
                    error = authError,
                    appVersion = BuildConfig.VERSION_NAME,
                    onSignIn = { id, password -> viewModel.signIn(id, password) },
                    onSignUp = { viewModel.signUp(it) },
                    onClearError = { viewModel.clearAuthError() },
                    reducedMotion = reducedMotion,
                )
                Stage.NEARBY -> {
                    val noticeText = engineNotice?.let { "Ride on ${it.name} ended" }
                    NearbyScreen(
                        bluetoothStatus = bleStatus,
                        devices = devices,
                        selectedId = selectedId,
                        scanning = scanning,
                        scanGeneration = scanGeneration,
                        nothingFound = nothingFound,
                        busyKey = busyKey,
                        error = error,
                        notice = noticeText,
                        previousRide = previousRide,
                        endingPreviousRide = endingPreviousRide,
                        onEndPreviousRide = { viewModel.endPreviousRide(it) },
                        onScan = { viewModel.scan() },
                        onUnlock = { viewModel.unlock(it) },
                        onSelect = { viewModel.select(it) },
                        onAllow = { viewModel.allowBluetooth() },
                        onOpenAccount = { viewModel.setPanelOpen(true) },
                        reducedMotion = reducedMotion,
                    )
                }
                Stage.RIDE -> ride?.let { activeRide ->
                    RideScreen(
                        ride = activeRide,
                        telemetry = telemetry,
                        linkLive = linkLive,
                        reconnecting = reconnecting,
                        engineState = engineState,
                        stopPending = stopPending,
                        actionableError = actionableError,
                        stopping = busyKey == "${activeRide.device.id}:lock",
                        unlocking = busyKey == "${activeRide.device.id}:unlock",
                        endingOnServer = busyKey == "${activeRide.device.id}:server-end",
                        error = error,
                        foreground = foreground,
                        onStop = { viewModel.stopRide() },
                        onUnlock = { viewModel.unlockAgain() },
                        onEndOnServer = { viewModel.endRideOnServer() },
                        onOpenAccount = { viewModel.setPanelOpen(true) },
                        reducedMotion = reducedMotion,
                    )
                }
            }
        }

        if (snapshot != null && session != null) {
            AccountDrawer(
                visible = panelOpen,
                session = session,
                accounts = snapshot.accounts,
                signupsOpen = snapshot.signupsOpen,
                busy = authBusy,
                rideActive = ride != null,
                error = authError,
                appVersion = BuildConfig.VERSION_NAME,
                state = AccountDrawerState(
                    myRides = viewModel.myRides,
                    adminRides = viewModel.adminRides,
                    fleet = viewModel.fleet,
                    bluetoothReady = bleStatus == BleAccessStatus.READY,
                    sharingLogs = sharingLogs,
                    refreshAccounts = { viewModel.retryAuth() },
                    setSignupsOpen = { viewModel.setSignupsOpen(it) },
                    setBanned = { id, banned -> viewModel.setBanned(id, banned) },
                    deleteAccount = { viewModel.deleteAccount(it) },
                    endAdminRide = { record -> viewModel.endAdminRide(record) },
                    endOwnRide = { record -> viewModel.endOwnRide(record) },
                    onShareLogs = { shareGate = true },
                    onSignOut = {
                        viewModel.setPanelOpen(false)
                        viewModel.signOut()
                    },
                    onAllowBluetooth = { viewModel.allowBluetooth() },
                ),
                onClose = { viewModel.setPanelOpen(false) },
            )
        }

        ShareLogsSheet(
            visible = shareGate,
            password = viewModel.logSharePassword,
            sharing = sharingLogs,
            onClose = { shareGate = false },
            onGranted = {
                shareGate = false
                viewModel.shareLogs()
            },
        )

        endConfirm?.let { confirm ->
            ConfirmDialog(
                title = "End ride on ${confirm.ride.name}?",
                confirmLabel = "End ride",
                onConfirm = { viewModel.confirmEndRide() },
                onDismiss = { viewModel.dismissEndConfirm() },
            )
        }
    }
}
