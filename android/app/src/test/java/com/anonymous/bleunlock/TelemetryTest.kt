package com.anonymous.bleunlock

import com.anonymous.bleunlock.data.protocol.parseStatusPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

private fun statusBody(vararg tlvs: ByteArray): ByteArray {
    val payload = tlvs.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
    val declared = payload.size
    return byteArrayOf(0x00, 0x00, 0x49, 0x44, 0x52, ((declared shr 8) and 0xff).toByte(), (declared and 0xff).toByte()) + payload
}

private fun tlv(tag: Int, vararg value: Byte): ByteArray =
    byteArrayOf(tag.toByte(), value.size.toByte()) + value

class TelemetryTest {

    /** Finding 23: 4-byte unsigned fields must not interpret the sign bit. */
    @Test
    fun `odometer with high bit set decodes unsigned`() {
        val body = statusBody(tlv(0x26, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        val status = parseStatusPacket(body)
        assertNotNull(status)
        assertEquals(429496729.5, status!!.telemetry.odometerKm!!, 0.001)
    }

    @Test
    fun `pack current with high bit set decodes unsigned before the offset`() {
        val body = statusBody(tlv(0x05, 0x80.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte()))
        val status = parseStatusPacket(body)
        assertNotNull(status)
        assertEquals(21474836.48 - 655.0, status!!.telemetry.packCurrent!!, 0.01)
    }

    @Test
    fun `small values are unchanged`() {
        val body = statusBody(tlv(0x26, 0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x64.toByte()))
        val status = parseStatusPacket(body)
        assertNotNull(status)
        assertEquals(10.0, status!!.telemetry.odometerKm!!, 0.001)
    }

    @Test
    fun `ignition and wheel decode from one-byte fields`() {
        val body = statusBody(tlv(0x75, 0x01.toByte()) + tlv(0x76, 0x00.toByte()))
        val status = parseStatusPacket(body)
        assertNotNull(status)
        assertEquals(1, status!!.ignition)
        assertEquals(0, status.wheel)
        assertEquals(true, status.telemetry.ignitionOn)
        assertEquals(false, status.telemetry.wheelLocked)
    }
}
