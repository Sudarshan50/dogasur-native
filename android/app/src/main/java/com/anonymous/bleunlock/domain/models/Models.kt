package com.anonymous.bleunlock.domain.models

/** A peripheral discovered during the scan. `id` is the BLE MAC on Android. */
data class BleDevice(
    val id: String,
    val name: String?,
    val rssi: Int?,
)

data class BleWriteTarget(
    val serviceUuid: String,
    val characteristicUuid: String,
)

enum class BleWriteType { WITH_RESPONSE, WITHOUT_RESPONSE }

enum class BleReadiness { READY, DENIED, OFF, UNSUPPORTED }

data class UnlockResult(
    val deviceId: String,
    val deviceName: String?,
)

data class VehicleTelemetry(
    val speedKmh: Double? = null,
    val socPercent: Double? = null,
    val rangeKm: Double? = null,
    val odometerKm: Double? = null,
    val tripKm: Double? = null,
    val packVoltage: Double? = null,
    val packCurrent: Double? = null,
    val packTempC: Double? = null,
    val bmsState: String? = null,
    val thermalRunaway: Boolean? = null,
    val mcsTempC: Double? = null,
    val mcuState: String? = null,
    val operatingMode: String? = null,
    val internalBatteryV: Double? = null,
    val externalBatteryV: Double? = null,
    val internalCharging: Boolean? = null,
    val gsmSignal: Int? = null,
    val ignitionOn: Boolean? = null,
    val wheelLocked: Boolean? = null,
    val faultActive: Boolean? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

enum class Role(val json: String) {
    ADMIN("admin"),
    USER("user");

    companion object {
        fun fromJson(value: String?): Role = if (value == "admin") ADMIN else USER
    }
}

data class PublicAccount(
    val id: String,
    val name: String,
    val role: Role,
    val banned: Boolean,
)

data class Session(
    val id: String,
    val name: String,
    val role: Role,
)

data class AuthSnapshot(
    val session: Session?,
    val signupsOpen: Boolean,
    val accounts: List<PublicAccount>,
)

data class NewAccountInput(
    val id: String,
    val name: String,
    val password: String,
)

/** A failure the person can act on. The message is safe to show. */
sealed class AuthFailure(message: String) : Exception(message)

/** The API refused the call and told us whether sign-up is open. */
class AuthRejected(
    message: String,
    val signupsOpen: Boolean,
    /** The stored sign-in was refused, so the phone is signed out now. */
    val signedOut: Boolean = false,
) : AuthFailure(message)

/** The API could not be reached. */
class AuthUnavailable(
    message: String = "Could not reach Dogasur. Check the connection and try again.",
) : AuthFailure(message)

/** A ride as the admin sees it. Times are ISO strings; `endedAt` is null while it is still going. */
data class RideRecord(
    val id: String,
    val riderId: String,
    val riderName: String,
    val deviceName: String,
    val startedAt: String,
    val endedAt: String?,
)

data class RideLog(
    val active: List<RideRecord>,
    val history: List<RideRecord>,
    /** The API's clock when it answered. */
    val serverTime: String,
)

/** What the phone reports when a ride begins. `startedAt` is this phone's clock. */
data class RideStart(
    val deviceName: String,
    val deviceId: String,
    val startedAt: Long,
)

enum class LogLevel { INFO, CMD, OK, WARN, ERROR }

data class LogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val message: String,
)

/** A ride held on this phone. `rideID` is the stable identity used by the intent journal, the outbox, and the STOP PendingIntent. */
data class ActiveRide(
    val rideID: String,
    val device: BleDevice,
    val name: String,
    val startedAt: Long,
)

data class LockNotice(
    val deviceId: String,
    val name: String,
)
