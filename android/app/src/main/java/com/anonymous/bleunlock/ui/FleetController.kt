package com.anonymous.bleunlock.ui

import com.anonymous.bleunlock.domain.interfaces.BleRadio
import com.anonymous.bleunlock.domain.interfaces.Logger
import com.anonymous.bleunlock.domain.interfaces.RideGateway
import com.anonymous.bleunlock.domain.interfaces.ScanHandle
import com.anonymous.bleunlock.domain.models.ActiveRide
import com.anonymous.bleunlock.domain.models.BleDevice
import com.anonymous.bleunlock.domain.models.RideRecord
import com.anonymous.bleunlock.services.RideEngine
import com.anonymous.bleunlock.ui.format.plainBleError
import com.anonymous.bleunlock.ui.format.signalLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private const val HEARD_WITHIN_MS = 12_000L

data class FleetBike(
    val id: String,
    val title: String,
    val detail: String,
    val rssi: Int?,
    val inRange: Boolean,
    val inUse: Boolean,
    val outcome: String?,
)

/**
 * The admin Fleet scan. It watches nearby bikes until an unlock or lock needs
 * the radio, then pauses, talks to one bike at a time through the engine, and
 * watches again.
 */
class FleetController(
    private val radio: BleRadio,
    private val engineProvider: suspend () -> RideEngine,
    private val rides: RideGateway,
    private val logger: Logger,
    private val scope: CoroutineScope,
) {
    val bikes = MutableStateFlow<List<FleetBike>>(emptyList())
    val scanning = MutableStateFlow(false)
    val acting = MutableStateFlow(false)
    val actingId = MutableStateFlow<String?>(null)
    val status = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)

    private var devices = listOf<BleDevice>()
    private var activeRides = listOf<RideRecord>()
    private var ownRide: ActiveRide? = null
    private val outcomes = HashMap<String, String>()
    private var watchJob: Job? = null
    private var watch: ScanHandle? = null
    private var wanted = false

    /** `blocked` while a ride is held on this phone — Fleet never acts under it. */
    var blocked = false
        private set

    /** Fires after a lock closes someone's ride on the server, so the admin log refreshes. */
    var onRidesChanged: (() -> Unit)? = null

    fun configure(active: Boolean, blocked: Boolean, activeRides: List<RideRecord>, ownRide: ActiveRide?) {
        this.blocked = blocked
        this.activeRides = activeRides
        this.ownRide = ownRide
        republish()
        if (active && !wanted) {
            wanted = true
            startWatch()
        } else if (!active && wanted) {
            wanted = false
            stopWatch()
        }
    }

    private fun startWatch() {
        if (watchJob != null) return
        watchJob = scope.launch {
            try {
                val handle = radio.watchYcLocks(HEARD_WITHIN_MS) { found ->
                    devices = found
                    republish()
                }
                watch = handle
                scanning.value = true
            } catch (caught: Exception) {
                error.value = plainBleError(caught, "Could not scan. Check Bluetooth and reopen Fleet.")
            }
        }
    }

    private fun stopWatch() {
        watchJob?.cancel()
        watchJob = null
        scanning.value = false
        error.value = null
        scope.launch { watch?.stop() }
        watch = null
    }

    private fun present(): List<FleetBike> {
        val byName = activeRides.associateBy { it.deviceName.uppercase() }
        val ownName = ownRide?.name?.uppercase()
        val seen = mutableSetOf<String>()
        val nearby = devices.map { device ->
            val key = (device.name ?: "").uppercase()
            if (key.isNotEmpty()) seen.add(key)
            val ride = if (key.isNotEmpty()) byName[key] else null
            val isOwn = ownRide != null && (device.id == ownRide!!.device.id || (key.isNotEmpty() && key == ownName))
            FleetBike(
                id = device.id,
                title = ride?.riderName ?: device.name ?: "Dogasur",
                detail = when {
                    isOwn -> "${device.name ?: "Dogasur"} · Your ride"
                    ride != null -> "${device.name ?: "Dogasur"} · ${signalLabel(device.rssi)}"
                    else -> signalLabel(device.rssi)
                },
                rssi = device.rssi,
                inRange = !isOwn,
                inUse = ride != null || isOwn,
                outcome = outcomes[device.id],
            )
        }.sortedWith(compareByDescending<FleetBike> { it.inUse }.thenByDescending { it.rssi ?: -999 })
        val away = activeRides.filter { !seen.contains(it.deviceName.uppercase()) }.map { ride ->
            val isOwn = ownName != null && ride.deviceName.uppercase() == ownName
            FleetBike(
                id = "away-${ride.id}",
                title = ride.riderName,
                detail = if (isOwn) "${ride.deviceName} · Your ride" else "${ride.deviceName} · Not in range",
                rssi = null,
                inRange = false,
                inUse = true,
                outcome = null,
            )
        }
        return nearby + away
    }

    private fun republish() {
        bikes.value = present()
    }

    fun unlock(id: String) = run("unlock", listOf(id))
    fun lock(id: String) = run("lock", listOf(id))
    fun unlockAll() = run("unlock", bikes.value.filter { it.inRange }.map { it.id })
    fun lockAll() = run("lock", bikes.value.filter { it.inRange }.map { it.id })

    private fun run(kind: String, ids: List<String>) {
        if (acting.value || blocked || ids.isEmpty()) return
        acting.value = true
        error.value = null
        scope.launch {
            val handle = watch
            if (handle != null) {
                stopWatch()
                wanted = true
            }
            var done = 0
            var failed = 0
            var endedRide = false
            try {
                for (id in ids) {
                    val device = devices.firstOrNull { it.id == id } ?: continue
                    val title = bikes.value.firstOrNull { it.id == id }?.title ?: device.name ?: "Dogasur"
                    val rideId = activeRides.firstOrNull { it.deviceName.equals(device.name, ignoreCase = true) }?.id
                    actingId.value = id
                    status.value = "${if (kind == "unlock") "Unlocking" else "Locking"} $title"
                    try {
                        engineProvider().fleetOp(device, unlock = kind == "unlock")
                        done += 1
                        var outcome = if (kind == "unlock") "Unlocked" else "Locked"
                        if (kind == "lock" && rideId != null) {
                            try {
                                rides.end(rideId)
                                endedRide = true
                            } catch (_: Exception) {
                                outcome = "Locked, but the ride is still open. Lock it again to close it."
                            }
                        }
                        outcomes[id] = outcome
                    } catch (caught: Exception) {
                        failed += 1
                        outcomes[id] = plainBleError(caught, "That did not finish. Move closer and try again.")
                    }
                    republish()
                }
            } finally {
                actingId.value = null
                acting.value = false
                if (endedRide) onRidesChanged?.invoke()
                if (wanted) startWatch()
            }
            val verb = if (kind == "unlock") "Unlocked" else "Locked"
            status.value = if (ids.size > 1) {
                if (failed == 0) "$verb $done" else "$verb $done. $failed could not be reached."
            } else {
                null
            }
        }
    }
}
