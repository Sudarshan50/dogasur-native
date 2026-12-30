import Foundation

/// CRC-16 as used by the YC v2 protocol — a faithful port of `YcBleSessionKey.b(byte[])`.
/// Returns the 2-byte result in `[hi, lo]` order (the order appended to messages).
func crc16(_ data: [UInt8]) -> (UInt8, UInt8) {
    var i = 65535
    for byte in data {
        let i2 = (((i << 8) | (i >> 8)) & 0xffff) ^ (Int(byte) & 0xff)
        let i3 = i2 ^ ((i2 & 0xff) >> 4)
        let i4 = i3 ^ ((i3 << 12) & 0xffff)
        i = i4 ^ (((i4 & 0xff) << 5) & 0xffff)
    }
    return (UInt8(((i & 0xffff) >> 8) & 0xff), UInt8(i & 0xff))
}
