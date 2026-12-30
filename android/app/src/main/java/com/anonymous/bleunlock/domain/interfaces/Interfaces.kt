package com.anonymous.bleunlock.domain.interfaces

import com.anonymous.bleunlock.domain.models.AuthSnapshot
import com.anonymous.bleunlock.domain.models.BleDevice
import com.anonymous.bleunlock.domain.models.NewAccountInput
import com.anonymous.bleunlock.domain.models.RideLog
import com.anonymous.bleunlock.domain.models.RideRecord
import com.anonymous.bleunlock.domain.models.RideStart
import kotlinx.coroutines.flow.StateFlow

interface Logger {
    fun info(message: String)
    fun cmd(message: String)
    fun ok(message: String)
    fun warn(message: String)
    fun error(message: String)
}

interface ScanHandle {
    suspend fun stop()
}

/**
 * One physical GATT link, owned by exactly one engine link job. The expected
 * reply is installed before each write (decision 3); the write call returns at
 * ATT-completion, never waiting for the application reply.
 */
interface BleLink {
    val deviceId: String

    /** Fires once when the link drops unexpectedly. Replaced per link epoch. */
    var onDropped: ((reason: String) -> Unit)?

    /** Enables notifications (CCCD) and routes every notification to `onData`. */
    suspend fun enableNotifications(
        serviceUuid: String,
        characteristicUuid: String,
        onData: (bytes: ByteArray) -> Unit,
    )

    /** Writes bytes; returns at ATT completion, serialized on this link. */
    suspend fun write(serviceUuid: String, characteristicUuid: String, bytes: ByteArray, withResponse: Boolean)

    /** Tears the link down. Idempotent. */
    fun close(reason: String)
}

/**
 * BLE radio abstraction (DIP): scanning and connection factory. It owns no ride
 * state; every connection it returns belongs to the caller.
 */
interface BleRadio {
    /** Live adapter power state; reconnect attempts park while this is false. */
    val adapterOn: StateFlow<Boolean>

    /** Scans for the peripheral identified by `bleId` (MAC, or YC name carrying it). */
    suspend fun scanAndFind(bleId: String, timeoutMs: Long): BleDevice

    /**
     * Scans for all nearby YC locks (advertised name "YC<mac>"), strongest signal first.
     * `onUpdate` receives the set so far as devices are heard.
     */
    suspend fun scanForYcLocks(
        timeoutMs: Long,
        onUpdate: ((devices: List<BleDevice>) -> Unit)? = null,
    ): List<BleDevice>

    /** Stops the in-progress `scanForYcLocks` scan early, resolving it with what was found so far. */
    fun stopScanNow()

    /** Streams nearby locks until `stop` resolves. A bike quiet for `windowMs` drops off. */
    suspend fun watchYcLocks(
        windowMs: Long,
        onUpdate: (devices: List<BleDevice>) -> Unit,
    ): ScanHandle

    /**
     * Opens a link: tears down any previous link to this device, connects,
     * negotiates MTU, discovers services. The caller owns the returned link.
     * `onPhase` reports CONNECTING vs DISCOVERING for the engine state machine.
     */
    suspend fun openConnection(deviceId: String, onPhase: (ConnectPhase) -> Unit = {}): BleLink
}

enum class ConnectPhase { CONNECTING, DISCOVERING }

/** Sign-in, rider sign-up, and the admin controls. */
interface AuthGateway {
    suspend fun restore(): AuthSnapshot
    suspend fun signIn(id: String, password: String): AuthSnapshot
    suspend fun signUp(input: NewAccountInput): AuthSnapshot
    suspend fun setSignupsOpen(open: Boolean): AuthSnapshot
    suspend fun setBanned(id: String, banned: Boolean): AuthSnapshot
    suspend fun deleteAccount(id: String): AuthSnapshot
    suspend fun signOut(): AuthSnapshot
}

/** Ride records on the Dogasur API. */
interface RideGateway {
    suspend fun start(ride: RideStart): String
    suspend fun stop(rideId: String, endedAt: Long)
    suspend fun status(rideId: String): RideRecord
    /** Admin only. */
    suspend fun list(): RideLog
    /** The signed-in rider's own rides, scoped to their account only. */
    suspend fun mine(): RideLog
    /** Admin only. Closes a rider's open ride after their bike was locked. */
    suspend fun end(rideId: String)
}
