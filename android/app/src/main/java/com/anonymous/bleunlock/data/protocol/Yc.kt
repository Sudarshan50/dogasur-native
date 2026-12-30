package com.anonymous.bleunlock.data.protocol

import com.anonymous.bleunlock.BuildConfig

/**
 * YC v2 BLE protocol constants — the magic numbers the lock
 * firmware expects and must not be changed.
 */
object Yc {
    /** Frame start marker for commands sent to the lock ("YA"). */
    val MSG_START = byteArrayOf(0x59, 0x41)

    /** Frame start marker for the lock's responses ("YB"). */
    val MSG_START_RESPONSE = byteArrayOf(0x59, 0x42)

    /** Frame end marker ("ED"). */
    val MSG_END = byteArrayOf(0x45, 0x44)

    /** 2-byte length header (second byte = payload length). */
    val MSG_LEN = byteArrayOf(0x00, 0x03)

    /** "get session key" command payload ("sSK"). */
    val SESSION_KEY_DATA = byteArrayOf(0x73, 0x53, 0x4b)

    /** Packet type tag for the get-session-key command ('s'). */
    const val PACKET_TYPE_GET_SESSION_KEY = 0x73

    /** Packet type tag for a control command ('A'). */
    const val PACKET_TYPE_CONTROL_COMMAND = 0x41

    /** TLV tag carrying the session key in the handshake response (0x80). */
    const val TLV_SESSION_KEY = 0x80

    /** Unlock command payload ("CW0"). */
    val UNLOCK_DATA = byteArrayOf(0x43, 0x57, 0x30)

    /** Lock command payload ("CI0"). */
    val LOCK_DATA = byteArrayOf(0x43, 0x49, 0x30)

    /** Power-on command payload ("CI1"). */
    val POWER_ON_DATA = byteArrayOf(0x43, 0x49, 0x31)

    /** Get-status command payload ("IGS", 12-byte status for yulu_connect_v2). */
    val GET_STATUS_DATA = byteArrayOf(0x49, 0x47, 0x53)

    /** Additional authenticated data for AES-CCM ("yulu_connect"). */
    val AAD = byteArrayOf(0x79, 0x75, 0x6c, 0x75, 0x5f, 0x63, 0x6f, 0x6e, 0x6e, 0x65, 0x63, 0x74)

    /** Packet type for a status query ('S'). */
    const val PACKET_TYPE_GET_STATUS_4 = 0x53

    /** Packet type for a status query ('I'). */
    const val PACKET_TYPE_GET_STATUS_12 = 0x49

    /** Control-response status codes that mean the command's end-state is reached. */
    val CONTROL_SUCCESS_STATUSES = setOf("OK", "IS")
}

/**
 * Two crypto stacks exist in the field; both stay so a probe can
 * enumerate: `ccm-*` is `YcBleSessionKey` (AES-CCM), `cbc-*` is the Yuma SDK's
 * `SymmetricEncryptionImpl` (AES-CBC/NoPadding). Nearby rides use the first.
 */
enum class CryptoMode(val wire: String) {
    CCM_K1("ccm-k1"),
    CCM_K2("ccm-k2"),
    CBC_K2_ZERO("cbc-k2-zero"),
    CBC_K2_PKCS7("cbc-k2-pkcs7"),
    CBC_K1_ZERO("cbc-k1-zero"),
    CBC_K1_PKCS7("cbc-k1-pkcs7");

    val isCcm: Boolean get() = wire.startsWith("ccm")
    val isPkcs7: Boolean get() = wire.endsWith("pkcs7")

    companion object {
        /** The cipher stack that the nearby lock and unlock sequence uses. */
        val WORKING = CCM_K1
    }
}

/** Pre-shared session key, injected at build time (`YC_DEFAULT_KEY_HEX`). */
val KEY_YC: ByteArray by lazy { hexToBytes(BuildConfig.YC_DEFAULT_KEY_HEX) }

/** Yuma SDK default key, injected at build time (`YUMA_SDK_KEY_HEX`). */
val KEY_SDK: ByteArray by lazy { hexToBytes(BuildConfig.YUMA_SDK_KEY_HEX) }

/** Yuma SDK fixed nonce/IV, injected at build time (`YUMA_SDK_NONCE_HEX`). */
val NONCE_SDK: ByteArray by lazy { hexToBytes(BuildConfig.YUMA_SDK_NONCE_HEX) }

private fun hexToBytes(hex: String): ByteArray {
    require(hex.length % 2 == 0) { "hex length must be even" }
    return ByteArray(hex.length / 2) { i ->
        ((hex[i * 2].digitToInt(16) shl 4) or hex[i * 2 + 1].digitToInt(16)).toByte()
    }
}

object IgsTlv {
    const val BMS_PACK_VOLTAGE = 0x04
    const val BMS_PACK_CURRENT = 0x05
    const val BMS_TEMPERATURE = 0x06
    const val BMS_STATE_OF_CHARGE = 0x08
    const val BMS_STATE = 0x11
    const val BMS_THERMAL_RUNAWAY = 0x12
    const val MCS_TEMPERATURE = 0x21
    const val REMAINING_MILEAGE = 0x22
    const val VEHICLE_SPEED = 0x24
    const val ODOMETER = 0x26
    const val MCU_STATE = 0x2b
    const val OPERATING_MODE = 0x41
    const val GSM_SIGNAL = 0x69
    const val IGNITION = 0x75
    const val WHEEL = 0x76
    const val INTERNAL_BATTERY_VOLTAGE = 0x78
    const val EXTERNAL_BATTERY_VOLTAGE = 0x79
    const val INTERNAL_BATTERY_CHARGE_STATUS = 0x7a
}

val BMS_STATES = listOf(
    "Standby", "Closing Fets", "Precharging", "Opening Fets",
    "Charge", "Drive", "Fault", "Critical Fault",
)

val MCU_STATES = listOf(
    "Off", "Initialize", "Ready", "Shutdown",
    "Fault", "Standby", "De-rated Performance", "ASC",
)

val OPERATING_MODES = listOf("Park", "Ride", "Relocation", "Swap", "Fault")

/** Tag, one-byte length, then value. A truncated entry ends the walk. */
fun walkTlv(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, visit: (tag: Int, value: ByteArray) -> Unit) {
    var i = offset
    val end = offset + length
    while (i + 2 <= end) {
        val tag = bytes[i].toInt() and 0xff
        val len = bytes[i + 1].toInt() and 0xff
        if (i + 2 + len > end) break
        visit(tag, bytes.copyOfRange(i + 2, i + 2 + len))
        i += 2 + len
    }
}

/**
 * Derives the 13-byte CCM nonce from the peripheral MAC address:
 * `mac[0..5] || mac[0..5] || 0x00`.
 */
fun makeNonce(bleId: String): ByteArray {
    val clean = bleId.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    require(clean.length == 12) { "Expected a 6-byte BLE MAC address, got \"$bleId\"" }
    val mac = ByteArray(6) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    return mac + mac + byteArrayOf(0x00)
}
