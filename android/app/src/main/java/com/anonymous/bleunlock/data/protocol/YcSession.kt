package com.anonymous.bleunlock.data.protocol

import com.anonymous.bleunlock.data.crypto.aesCbcCrypt
import com.anonymous.bleunlock.data.crypto.aesCcmEncrypt
import com.anonymous.bleunlock.data.crypto.aesCtrCrypt
import com.anonymous.bleunlock.domain.models.VehicleTelemetry

class YcResponse(
    val packetType: Int,
    val statusCode: String?,
    val isSessionResponse: Boolean,
    val body: ByteArray,
    val ignition: Int? = null,
    val wheel: Int? = null,
    val telemetry: VehicleTelemetry? = null,
)

/** Pads `message` to a multiple of 16 (zero-fill or PKCS#7). */
private fun pad16(message: ByteArray, pkcs7: Boolean): ByteArray {
    val padLen = 16 - (message.size % 16)
    val count = if (pkcs7) padLen else if (padLen == 16) 0 else padLen
    val fill = if (pkcs7) padLen else 0
    return message + ByteArray(count) { fill.toByte() }
}

/** Strips zero-fill or PKCS#7 padding added by `pad16`. */
private fun stripPadding(data: ByteArray, pkcs7: Boolean): ByteArray {
    if (!pkcs7) {
        if (data.size >= 4) {
            val declaredLen = ((data[0].toInt() and 0xff) shl 8) or (data[1].toInt() and 0xff)
            val total = 2 + declaredLen + 2
            if (total <= data.size) return data.copyOfRange(0, total)
        }
        var end = data.size
        while (end > 0 && data[end - 1].toInt() == 0) end -= 1
        return data.copyOfRange(0, end)
    }
    val padLen = data[data.size - 1].toInt() and 0xff
    if (padLen < 1 || padLen > 16 || padLen > data.size) throw ProtocolException("YC CBC invalid PKCS#7 padding")
    for (i in data.size - padLen until data.size) {
        if ((data[i].toInt() and 0xff) != padLen) throw ProtocolException("YC CBC invalid PKCS#7 padding")
    }
    return data.copyOfRange(0, data.size - padLen)
}

/**
 * The YC v2 session: framing, the session-key lifecycle, and the crypto stack.
 *
 * `msgLen(2) + payload + CRC(2)` is encrypted (CCM, or CBC for the SDK modes)
 * and wrapped in "YA"..."ED". CCM responses from the lock are pure AES-CTR
 * ciphertext (no CCM tag) in "YB"..."ED" frames.
 *
 * A get-session-key response replaces the last 4 bytes of the session key via
 * the 0x80 TLV, so one session instance must be kept for the whole link.
 */
class YcSession(
    bleId: String,
    private val mode: CryptoMode = CryptoMode.WORKING,
    sessionKeyOverride: ByteArray? = null,
) {

    private val sessionKey: ByteArray = sessionKeyOverride?.copyOf() ?: initialKey()
    private val nonce: ByteArray = if (mode.isCcm) makeNonce(bleId) else NONCE_SDK.copyOf()

    private fun initialKey(): ByteArray =
        if (mode == CryptoMode.CCM_K1 || mode == CryptoMode.CBC_K1_ZERO || mode == CryptoMode.CBC_K1_PKCS7) {
            KEY_YC.copyOf()
        } else {
            KEY_SDK.copyOf()
        }

    fun getSessionKey(): ByteArray = sessionKey.copyOf()

    fun getNonce(): ByteArray = nonce.copyOf()

    /** Builds a framed, encrypted command: "YA" + AES-CCM(msgLen + payload + CRC16) + "ED". */
    fun buildCommand(payload: ByteArray): ByteArray {
        val body = byteArrayOf(Yc.MSG_LEN[0], payload.size.toByte()) + payload
        val message = body + crc16(body)
        val encrypted = if (mode.isCcm) {
            aesCcmEncrypt(sessionKey, nonce, Yc.AAD, message)
        } else {
            aesCbcCrypt(sessionKey, nonce, pad16(message, mode.isPkcs7), encrypt = true)
        }
        return Yc.MSG_START + encrypted + Yc.MSG_END
    }

    /** Side-effect-free CRC check so a `FrameReader` can ignore "ED" bytes inside ciphertext. */
    fun isValidResponseFrame(frame: ByteArray): Boolean {
        if (frame.size < 7) return false
        return try {
            val plaintext = decryptResponsePayload(frame.copyOfRange(2, frame.size - 2))
            plaintext != null && crcMatches(plaintext)
        } catch (_: Exception) {
            false
        }
    }

    /** Parses a "YB"..."ED" response frame; applies the session-key TLV before returning. */
    fun parseResponse(frame: ByteArray): YcResponse {
        val plaintext = decryptResponsePayload(frame.copyOfRange(2, frame.size - 2))
            ?: throw ProtocolException("YC response too short")
        if (!crcMatches(plaintext)) throw ProtocolException("YC CRC mismatch")

        val body = plaintext.copyOfRange(0, plaintext.size - 2)
        if (body.size < 3) throw ProtocolException("YC response body too short")

        val packetType = body[2].toInt() and 0xff
        var statusCode: String? = null
        if (packetType == Yc.PACKET_TYPE_CONTROL_COMMAND && body.size >= 5) {
            statusCode = String(body, 3, 2, Charsets.US_ASCII)
        }

        var isSessionResponse = false
        if (packetType == Yc.PACKET_TYPE_GET_SESSION_KEY) {
            isSessionResponse = true
            if (!applySessionKey(body)) {
                throw ProtocolException("YC session-key response did not contain a valid session key")
            }
        }

        var ignition: Int? = null
        var wheel: Int? = null
        var telemetry: VehicleTelemetry? = null
        if (packetType == Yc.PACKET_TYPE_GET_STATUS_4 || packetType == Yc.PACKET_TYPE_GET_STATUS_12) {
            val status = parseStatusPacket(body)
            if (status != null) {
                ignition = status.ignition
                wheel = status.wheel
                // Every recognized present field is admitted (finding 22 — no gate).
                telemetry = status.telemetry
            }
        }

        return YcResponse(packetType, statusCode, isSessionResponse, body, ignition, wheel, telemetry)
    }

    private fun decryptResponsePayload(encrypted: ByteArray): ByteArray? {
        if (mode.isCcm) {
            val plaintext = aesCtrCrypt(sessionKey, nonce, encrypted)
            return if (plaintext.size >= 5) plaintext else null
        }
        if (encrypted.size % 16 != 0) return null
        val plaintext = stripPadding(aesCbcCrypt(sessionKey, nonce, encrypted, encrypt = false), mode.isPkcs7)
        return if (plaintext.size >= 5) plaintext else null
    }

    private fun crcMatches(plaintext: ByteArray): Boolean {
        val expected = crc16(plaintext.copyOfRange(0, plaintext.size - 2))
        return plaintext[plaintext.size - 2] == expected[0] && plaintext[plaintext.size - 1] == expected[1]
    }

    /**
     * The payload after the 7-byte header is a TLV list. The value of tag
     * 0x80 overwrites the last 4 bytes of the session key.
     */
    private fun applySessionKey(body: ByteArray): Boolean {
        if (body.size <= 7) return false
        var updated = false
        walkTlv(body, 7) { tag, value ->
            if (tag == Yc.TLV_SESSION_KEY && value.size >= 4) {
                for (j in 0 until 4) {
                    sessionKey[sessionKey.size - 1 - j] = value[value.size - 1 - j]
                }
                updated = true
            }
        }
        return updated
    }
}

class ProtocolException(message: String) : Exception(message)
