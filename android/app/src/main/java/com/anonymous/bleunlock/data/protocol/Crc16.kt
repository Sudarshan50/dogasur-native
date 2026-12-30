package com.anonymous.bleunlock.data.protocol

/**
 * CRC-16/CCITT-FALSE as used by the YC v2 protocol — faithful port of
 * `YcBleSessionKey.b(byte[])` from the decompiled app. Big-endian [hi, lo] output.
 */
fun crc16(data: ByteArray): ByteArray {
    var crc = 65535
    for (byte in data) {
        val i2 = (((crc shl 8) or (crc ushr 8)) and 0xffff) xor (byte.toInt() and 0xff)
        val i3 = i2 xor ((i2 and 0xff) shr 4)
        val i4 = i3 xor ((i3 shl 12) and 0xffff)
        crc = i4 xor (((i4 and 0xff) shl 5) and 0xffff)
    }
    return byteArrayOf(((crc and 0xffff) shr 8).toByte(), (crc and 0xff).toByte())
}
