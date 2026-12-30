package com.anonymous.bleunlock.data.protocol

import com.anonymous.bleunlock.domain.models.VehicleTelemetry
import kotlin.math.round

private const val STATUS_D = 0x44
private const val STATUS_R = 0x52

/** Unsigned big-endian decode. Width 4 goes through Long so the sign bit is never interpreted (finding 23). */
private fun u(bytes: ByteArray?, width: Int): Long? {
    if (bytes == null || bytes.size != width) return null
    var value = 0L
    for (byte in bytes) value = value * 256 + (byte.toInt() and 0xff)
    return value
}

private fun scale(value: Long?, factor: Double): Double? =
    value?.let { round(it * factor * 1000) / 1000 }

private fun offset(value: Long?, factor: Double, subtract: Double): Double? =
    value?.let { round((it * factor - subtract) * 1000) / 1000 }

private fun bmsState(value: Long?): String? =
    value?.let { if (it >= 0 && it < BMS_STATES.size - 1) BMS_STATES[it.toInt()] else "Critical Fault" }

private fun mcuState(value: Long?): String? =
    value?.let { if (it >= 0 && it < MCU_STATES.size - 1) MCU_STATES[it.toInt()] else "ASC" }

private fun operatingMode(value: Long?): String? =
    value?.let { if (it >= 0 && it < OPERATING_MODES.size - 1) OPERATING_MODES[it.toInt()] else "Fault" }

class StatusPacket(
    val telemetry: VehicleTelemetry,
    val ignition: Int?,
    val wheel: Int?,
)

/**
 * The firmware only decodes a status body when bytes 3–4
 * are "DR", and `BLEDataProcessing.c` walks only the TLV length stored at bytes 5–6.
 */
fun parseStatusPacket(body: ByteArray): StatusPacket? {
    if (body.size < 7 || (body[3].toInt() and 0xff) != STATUS_D || (body[4].toInt() and 0xff) != STATUS_R) {
        return null
    }
    val declared = ((body[5].toInt() and 0xff) shl 8) or (body[6].toInt() and 0xff)
    val tlv = mutableMapOf<Int, ByteArray>()
    walkTlv(body, 7, minOf(declared, body.size - 7)) { tag, value -> tlv[tag] = value }

    val thermal = u(tlv[IgsTlv.BMS_THERMAL_RUNAWAY], 1)
    val charging = u(tlv[IgsTlv.INTERNAL_BATTERY_CHARGE_STATUS], 1)
    val gsm = u(tlv[IgsTlv.GSM_SIGNAL], 1)
    val ignition = u(tlv[IgsTlv.IGNITION], 1)
    val wheel = u(tlv[IgsTlv.WHEEL], 1)

    var telemetry = VehicleTelemetry(
        socPercent = scale(u(tlv[IgsTlv.BMS_STATE_OF_CHARGE], 1), 0.5),
        speedKmh = scale(u(tlv[IgsTlv.VEHICLE_SPEED], 2), 0.1),
        rangeKm = scale(u(tlv[IgsTlv.REMAINING_MILEAGE], 2), 0.1),
        odometerKm = scale(u(tlv[IgsTlv.ODOMETER], 4), 0.1),
        packVoltage = scale(u(tlv[IgsTlv.BMS_PACK_VOLTAGE], 2), 0.01),
        packCurrent = offset(u(tlv[IgsTlv.BMS_PACK_CURRENT], 4), 0.01, 655.0),
        packTempC = offset(u(tlv[IgsTlv.BMS_TEMPERATURE], 2), 0.25, 30.0),
        bmsState = bmsState(u(tlv[IgsTlv.BMS_STATE], 1)),
        thermalRunaway = thermal?.let { it != 0L },
        mcsTempC = offset(u(tlv[IgsTlv.MCS_TEMPERATURE], 1), 1.0, 50.0),
        mcuState = mcuState(u(tlv[IgsTlv.MCU_STATE], 1)),
        operatingMode = operatingMode(u(tlv[IgsTlv.OPERATING_MODE], 1)),
        internalBatteryV = scale(u(tlv[IgsTlv.INTERNAL_BATTERY_VOLTAGE], 2), 0.01),
        externalBatteryV = scale(u(tlv[IgsTlv.EXTERNAL_BATTERY_VOLTAGE], 2), 0.01),
        internalCharging = charging?.let { it != 0L },
        gsmSignal = gsm?.toInt(),
        ignitionOn = ignition?.let { it != 0L },
        wheelLocked = wheel?.let { it != 0L },
    )
    telemetry = telemetry.copy(faultActive = isFaultActive(telemetry))
    return StatusPacket(telemetry, ignition?.toInt(), wheel?.toInt())
}

fun isFaultActive(t: VehicleTelemetry): Boolean =
    t.thermalRunaway == true ||
        t.bmsState == "Fault" ||
        t.bmsState == "Critical Fault" ||
        t.mcuState == "Fault" ||
        t.operatingMode == "Fault"

