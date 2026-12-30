package com.anonymous.bleunlock.ui

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anonymous.bleunlock.DogasurApp
import com.anonymous.bleunlock.di.AppContainer
import com.anonymous.bleunlock.domain.models.ActiveRide
import com.anonymous.bleunlock.domain.models.AuthRejected
import com.anonymous.bleunlock.domain.models.AuthSnapshot
import com.anonymous.bleunlock.domain.models.AuthUnavailable
import com.anonymous.bleunlock.domain.models.BleDevice
import com.anonymous.bleunlock.domain.models.LockNotice
import com.anonymous.bleunlock.domain.models.NewAccountInput
import com.anonymous.bleunlock.domain.models.RideLog
import com.anonymous.bleunlock.domain.models.RideRecord
import com.anonymous.bleunlock.domain.models.VehicleTelemetry
import com.anonymous.bleunlock.services.RideEngine
import com.anonymous.bleunlock.services.RideService
import com.anonymous.bleunlock.ui.format.plainBleError
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

enum class BleAccessStatus { CHECKING, READY, OFF, PERMISSION, DENIED, UNSUPPORTED }

/** Who is asking to confirm the notification STOP deep link. */
data class EndConfirm(val ride: ActiveRide)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val container: AppContainer = (application as DogasurApp).container
    private val logger = container.logger

    // ---------------------------------------------------------- service binding

    private var rideService: RideService? = null
    private val bound = MutableStateFlow(false)

    val engineState = MutableStateFlow(RideEngine.State.IDLE)
    val ride = MutableStateFlow<ActiveRide?>(null)
    val telemetry = MutableStateFlow<VehicleTelemetry?>(null)
    val linkLive = MutableStateFlow(false)
    val reconnecting = MutableStateFlow(false)
    val engineNotice = MutableStateFlow<LockNotice?>(null)
    val actionableError = MutableStateFlow<String?>(null)
    val stopPending = MutableStateFlow(false)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val service = (binder as RideService.LocalBinder).service
            rideService = service
            bound.value = true
            viewModelScope.launch { service.engine.state.collect { engineState.value = it } }
            viewModelScope.launch { service.engine.ride.collect { ride.value = it } }
            viewModelScope.launch { service.engine.observations.snapshot.collect { telemetry.value = it } }
            viewModelScope.launch { service.engine.linkLive.collect { linkLive.value = it } }
            viewModelScope.launch { service.engine.reconnecting.collect { reconnecting.value = it } }
            viewModelScope.launch { service.engine.notice.collect { engineNotice.value = it } }
            viewModelScope.launch { service.engine.actionableError.collect { actionableError.value = it } }
            viewModelScope.launch { service.engine.stopPending.collect { stopPending.value = it } }
            pendingDeepLink?.let {
                pendingDeepLink = null
                handleDeepLink(it)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            rideService = null
            bound.value = false
        }
    }

    private suspend fun engine(): RideEngine {
        bound.first { it }
        return rideService!!.engine
    }

    // ---------------------------------------------------------- auth

    val authReady = MutableStateFlow(false)
    val authSnapshot = MutableStateFlow<AuthSnapshot?>(null)
    val authBusy = MutableStateFlow(false)
    val authError = MutableStateFlow<String?>(null)
    val authUnreadable = MutableStateFlow(false)

    private fun runAuth(action: suspend () -> AuthSnapshot) {
        viewModelScope.launch {
            authBusy.value = true
            authError.value = null
            try {
                authSnapshot.value = action()
                authUnreadable.value = false
            } catch (caught: Exception) {
                if (caught is AuthRejected && caught.signedOut) {
                    authSnapshot.value = AuthSnapshot(null, caught.signupsOpen, emptyList())
                }
                authError.value = when (caught) {
                    is AuthUnavailable, is AuthRejected -> caught.message
                    else -> "That did not finish. Try again."
                }
            } finally {
                authBusy.value = false
            }
        }
    }

    fun signIn(id: String, password: String) = runAuth { container.auth.signIn(id, password) }
    fun signUp(input: NewAccountInput) = runAuth { container.auth.signUp(input) }
    fun signOut() = runAuth { container.auth.signOut() }
    fun setSignupsOpen(open: Boolean) = runAuth { container.auth.setSignupsOpen(open) }
    fun setBanned(id: String, banned: Boolean) = runAuth { container.auth.setBanned(id, banned) }
    fun deleteAccount(id: String) = runAuth { container.auth.deleteAccount(id) }
    fun retryAuth() = runAuth { container.auth.restore() }
    fun clearAuthError() { authError.value = null }

    // ---------------------------------------------------------- bluetooth access

    val bleStatus = MutableStateFlow(BleAccessStatus.CHECKING)

    val permissionRequests = MutableSharedFlow<Array<String>>(extraBufferCapacity = 1)
    val bluetoothEnableRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val settingsRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val prefs = application.getSharedPreferences("dogasur-ui", Context.MODE_PRIVATE)
    private var bleAsked = prefs.getBoolean("bleAsked", false)

    private fun adapter(): BluetoothAdapter? =
        (getApplication<Application>().getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun requiredBlePermissions(): Array<String> {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions += android.Manifest.permission.BLUETOOTH_SCAN
            permissions += android.Manifest.permission.BLUETOOTH_CONNECT
        }
        permissions += android.Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions += android.Manifest.permission.POST_NOTIFICATIONS
        }
        return permissions.toTypedArray()
    }

    private fun hasBlePermissions(): Boolean =
        requiredBlePermissions().all {
            ContextCompat.checkSelfPermission(getApplication(), it) == PackageManager.PERMISSION_GRANTED
        }

    fun refreshBleStatus(rationalePossible: Boolean = true) {
        bleStatus.value = when {
            getApplication<Application>().packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE).not() ||
                adapter() == null -> BleAccessStatus.UNSUPPORTED
            !hasBlePermissions() -> if (bleAsked && !rationalePossible) BleAccessStatus.DENIED else BleAccessStatus.PERMISSION
            adapter()?.isEnabled != true -> BleAccessStatus.OFF
            else -> BleAccessStatus.READY
        }
    }

    /** The system permission prompt is the permission UI; this fires it once per tap. */
    fun allowBluetooth() {
        when (bleStatus.value) {
            BleAccessStatus.DENIED -> settingsRequests.tryEmit(Unit)
            BleAccessStatus.OFF -> bluetoothEnableRequests.tryEmit(Unit)
            else -> {
                bleAsked = true
                prefs.edit().putBoolean("bleAsked", true).apply()
                permissionRequests.tryEmit(requiredBlePermissions())
            }
        }
    }

    fun onPermissionsResult(rationalePossible: Boolean) {
        refreshBleStatus(rationalePossible)
    }

    // ---------------------------------------------------------- nearby scan

    val devices = MutableStateFlow<List<BleDevice>>(emptyList())
    val selectedId = MutableStateFlow<String?>(null)
    val scanning = MutableStateFlow(false)
    val nothingFound = MutableStateFlow(false)
    val scanGeneration = MutableStateFlow(0)

    private var scanJob: Job? = null

    fun scan() {
        if (busyKey.value != null || scanning.value || ride.value != null || bleStatus.value != BleAccessStatus.READY) {
            logger.info("scan skipped (busy=${busyKey.value}, scanning=${scanning.value}, ride=${ride.value?.name ?: "none"})")
            return
        }
        scanning.value = true
        error.value = null
        nothingFound.value = false
        devices.value = emptyList()
        selectedId.value = null
        scanGeneration.value += 1
        logger.info("scan started")
        scanJob = viewModelScope.launch {
            try {
                val found = container.radio.scanForYcLocks(container.bleConfig.scanTimeoutMs) { update ->
                    applyFound(update)
                }
                applyFound(found)
                logger.info("scan finished with ${found.size} device(s)")
                if (found.isEmpty()) {
                    engineNotice.value = null
                    nothingFound.value = true
                }
            } catch (caught: Exception) {
                logger.error("scan failed (${caught.message})")
                error.value = plainBleError(caught, "Could not scan. Check Bluetooth and try again.")
            } finally {
                scanning.value = false
            }
        }
    }

    private fun applyFound(found: List<BleDevice>) {
        devices.value = found
        val current = selectedId.value
        if (current == null || found.none { it.id == current }) {
            selectedId.value = found.firstOrNull()?.id
        }
        if (found.isNotEmpty()) error.value = null
    }

    fun select(id: String) {
        selectedId.value = id
    }

    // ---------------------------------------------------------- ride actions

    val busyKey = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)
    val endConfirm = MutableStateFlow<EndConfirm?>(null)

    fun unlock(device: BleDevice) {
        if (busyKey.value != null) return
        if (scanning.value) {
            scanJob?.cancel()
            container.radio.stopScanNow()
            scanning.value = false
        }
        busyKey.value = "${device.id}:unlock"
        error.value = null
        logger.info("unlock tapped ${device.name ?: device.id}")
        viewModelScope.launch {
            try {
                // The FGS is promoted promptly from the visible ride-start flow.
                RideService.start(getApplication())
                engine().startRide(device)
                error.value = null
            } catch (caught: Exception) {
                logger.error("unlock failed (${caught.message}) — ride was not started")
                error.value = plainBleError(caught, "Could not unlock it. Move closer and try again.")
            } finally {
                busyKey.value = null
            }
        }
    }

    fun unlockAgain() {
        val active = ride.value ?: return
        if (busyKey.value != null) return
        busyKey.value = "${active.device.id}:unlock"
        error.value = null
        logger.info("unlock again tapped ${active.name}")
        viewModelScope.launch {
            try {
                engine().startRide(active.device)
                error.value = null
            } catch (caught: Exception) {
                logger.error("unlock again failed (${caught.message}) — ride stays on screen")
                error.value = plainBleError(caught, "Could not unlock it. Move closer and try again.")
            } finally {
                busyKey.value = null
            }
        }
    }

    fun stopRide(expectedRideID: String? = null) {
        val active = ride.value ?: return
        if (busyKey.value != null) return
        busyKey.value = "${active.device.id}:lock"
        error.value = null
        logger.info("stop tapped ${active.name}")
        viewModelScope.launch {
            try {
                engine().stopRide(expectedRideID)
            } catch (caught: Exception) {
                logger.error("stop failed (${caught.message}) — ride and timer stay on screen")
                error.value = plainBleError(caught, "Could not stop the ride. Move closer and try again. Your ride is still running.")
            } finally {
                busyKey.value = null
            }
        }
    }

    /** Ends the ride on the server only — no Bluetooth lock command (away from an already-off bike). */
    fun endRideOnServer() {
        val active = ride.value ?: return
        if (busyKey.value != null) return
        busyKey.value = "${active.device.id}:server-end"
        error.value = null
        viewModelScope.launch {
            try {
                container.outbox.stopNow(active.rideID, System.currentTimeMillis())
                engine().dropRide()
            } catch (caught: Exception) {
                logger.error("server-only end failed (${caught.message}) — ride stays on screen")
                error.value = "Could not end the ride on the server. Check your connection and try again."
            } finally {
                busyKey.value = null
            }
        }
    }

    // ---------------------------------------------------------- deep link

    private var pendingDeepLink: Uri? = null

    /** STOP action on the notification: exact URI + nonempty ride ID, validated against the live ride (finding 18). */
    fun handleDeepLink(uri: Uri) {
        if (uri.scheme != "dogesh-unlocker" || uri.host != "ride" || uri.path != "/end-confirm") return
        val rideId = uri.getQueryParameter("rideID")
        if (rideId.isNullOrEmpty()) {
            logger.warn("deep link without a ride id — ignoring")
            return
        }
        if (!bound.value) {
            pendingDeepLink = uri
            return
        }
        val active = ride.value ?: return
        if (rideId != active.rideID) {
            logger.warn("deep link ride id mismatch — ignoring")
            return
        }
        endConfirm.value = EndConfirm(active)
    }

    fun dismissEndConfirm() {
        endConfirm.value = null
    }

    fun confirmEndRide() {
        val confirm = endConfirm.value ?: return
        endConfirm.value = null
        // The accepted ride ID travels with STOP to the engine's durable-intent check (finding 18).
        stopRide(expectedRideID = confirm.ride.rideID)
    }

    // ---------------------------------------------------------- ride logs & fleet

    val myRides = RideLogController(container.rides, viewModelScope, mine = true)
    val adminRides = RideLogController(container.rides, viewModelScope, mine = false)
    val fleet = FleetController(container.radio, { engine() }, container.rides, logger, viewModelScope)

    val panelOpen = MutableStateFlow(false)
    val endingPreviousRide = MutableStateFlow(false)

    /** An earlier ride still open on the server (e.g. rider walked away after the bike turned off). */
    val previousRide = MutableStateFlow<RideRecord?>(null)

    fun setPanelOpen(open: Boolean) {
        panelOpen.value = open
        val session = authSnapshot.value?.session
        val admin = session?.role == com.anonymous.bleunlock.domain.models.Role.ADMIN
        adminRides.setEnabled(open && admin)
        myRides.setEnabled(session != null)
        if (!open) {
            fleet.configure(false, false, emptyList(), null)
        }
    }

    fun configureFleet() {
        val session = authSnapshot.value?.session
        val admin = session?.role == com.anonymous.bleunlock.domain.models.Role.ADMIN
        val active = panelOpen.value && admin && !scanning.value && busyKey.value == null && bleStatus.value == BleAccessStatus.READY
        fleet.configure(active, ride.value != null, adminRides.log.value?.active ?: emptyList(), ride.value?.let { ActiveRide(it.rideID, it.device, it.name, it.startedAt) })
    }

    fun refreshRideLogs() {
        myRides.refresh()
        val admin = authSnapshot.value?.session?.role == com.anonymous.bleunlock.domain.models.Role.ADMIN
        if (admin && panelOpen.value) adminRides.refresh()
    }

    fun endPreviousRide(record: RideRecord) {
        if (endingPreviousRide.value) return
        endingPreviousRide.value = true
        viewModelScope.launch {
            try {
                myRides.endRide(record.id)
            } catch (caught: Exception) {
                error.value = "Could not end the ride. Check your connection and try again."
            } finally {
                endingPreviousRide.value = false
            }
        }
    }

    /** True only when `record` is the server record of the ride held on this phone. */
    fun isLocalRide(record: RideRecord): Boolean {
        val active = ride.value ?: return false
        return container.outbox.isCurrentRide(record, active.rideID, active.name, active.startedAt)
    }

    // ---------------------------------------------------------- share logs

    val sharingLogs = MutableStateFlow(false)
    val logSharePassword = container.logSharePassword

    fun shareLogs() {
        if (sharingLogs.value) return
        viewModelScope.launch {
            sharingLogs.value = true
            try {
                container.logStore.share()
            } catch (caught: Exception) {
                error.value = "Could not share logs."
            } finally {
                sharingLogs.value = false
            }
        }
    }

    fun endAdminRide(record: RideRecord) {
        viewModelScope.launch {
            try {
                adminRides.endRide(record.id)
            } catch (caught: Exception) {
                error.value = "Could not end the ride. Check the connection and try again."
            }
        }
    }

    fun endOwnRide(record: RideRecord) {
        if (ride.value != null && isLocalRide(record)) {
            endRideOnServer()
            return
        }
        viewModelScope.launch {
            try {
                myRides.endRide(record.id)
            } catch (caught: Exception) {
                error.value = "Could not end the ride. Check the connection and try again."
            }
        }
    }

    // ---------------------------------------------------------- foreground

    val foreground = MutableStateFlow(true)

    fun setAppActive(active: Boolean) {
        foreground.value = active
        viewModelScope.launch {
            rideService?.engine?.setAppActive(active)
        }
    }

    // ---------------------------------------------------------- init

    init {
        getApplication<Application>().bindService(
            Intent(getApplication(), RideService::class.java),
            connection,
            Context.BIND_AUTO_CREATE,
        )
        viewModelScope.launch {
            try {
                authSnapshot.value = container.auth.restore()
                authUnreadable.value = false
            } catch (caught: Exception) {
                if (caught is AuthRejected) {
                    authUnreadable.value = false
                    authError.value = caught.message
                    authSnapshot.value = AuthSnapshot(null, caught.signupsOpen, emptyList())
                } else {
                    authError.value = if (caught is AuthUnavailable) caught.message else "Could not reach Dogasur. Check your connection."
                    authUnreadable.value = true
                    authSnapshot.value = AuthSnapshot(null, false, emptyList())
                }
            } finally {
                authReady.value = true
            }
        }
        refreshBleStatus()
        viewModelScope.launch {
            authSnapshot.collect { snapshot ->
                if (snapshot?.session != null && authReady.value) myRides.setEnabled(true)
            }
        }
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(ride, myRides.log) { active, log ->
                previousRide.value = if (active == null) log?.active?.firstOrNull() else null
            }.collect { }
        }
        viewModelScope.launch {
            // After a ride ends, the background stop call lands shortly before we re-check open rides.
            var hadRide = false
            ride.collect { active ->
                if (active != null) {
                    hadRide = true
                } else if (hadRide) {
                    hadRide = false
                    delay(2_000)
                    myRides.refresh()
                }
            }
        }
        fleet.onRidesChanged = { adminRides.refresh() }
    }

    override fun onCleared() {
        getApplication<Application>().unbindService(connection)
        super.onCleared()
    }
}
