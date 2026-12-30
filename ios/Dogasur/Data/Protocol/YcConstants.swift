import Foundation

/// YC v2 BLE protocol constants — the magic numbers the lock
/// firmware expects and must not be changed.
enum YC {
    /// Frame start marker for commands we send to the lock ("YA").
    static let msgStart: [UInt8] = [0x59, 0x41]
    /// Frame start marker for the lock's responses ("YB": 'Y' magic, 'B' = lock→app).
    static let msgStartResponse: [UInt8] = [0x59, 0x42]
    /// Frame end marker ("ED").
    static let msgEnd: [UInt8] = [0x45, 0x44]
    /// 2-byte length header (second byte = payload length).
    static let msgLen: [UInt8] = [0x00, 0x03]
    /// "get session key" command payload ("sSK").
    static let sessionKeyData: [UInt8] = [0x73, 0x53, 0x4b]
    /// Packet type tag for the get-session-key command ('s').
    static let packetTypeGetSessionKey: UInt8 = 0x73
    /// Packet type tag for a control command ('A').
    static let packetTypeControlCommand: UInt8 = 0x41
    /// TLV tag carrying the session key in the handshake response (0x80).
    static let tlvSessionKey: UInt8 = 0x80
    /// Unlock command payload ("CW0").
    static let unlockData: [UInt8] = [0x43, 0x57, 0x30]
    /// Lock command payload ("CI0").
    static let lockData: [UInt8] = [0x43, 0x49, 0x30]
    /// Power-on command payload ("CI1").
    static let powerOnData: [UInt8] = [0x43, 0x49, 0x31]
    /// Get-status command payload ("IGS").
    static let getStatusData: [UInt8] = [0x49, 0x47, 0x53]
    /// Pre-shared AES-128 session key. Injected at build time (see `Config/Secrets`).
    static let defaultKey: [UInt8] = hexBytes(Secrets.ycDefaultKeyHex)
    /// Additional authenticated data for AES-CCM ("yulu_connect").
    static let aad: [UInt8] = [0x79, 0x75, 0x6c, 0x75, 0x5f, 0x63, 0x6f, 0x6e, 0x6e, 0x65, 0x63, 0x74]
    /// Response status code "OK".
    static let resOk: [UInt8] = [0x4f, 0x4b]
    /// Packet type for a status query ('S').
    static let packetTypeGetStatus4: UInt8 = 0x53
    /// Packet type for a status query ('I').
    static let packetTypeGetStatus12: UInt8 = 0x49

    /// Pre-shared key used by `YcBleSessionKey`.
    static let keyYc = defaultKey
    /// Default key used by the Yuma SDK. Injected at build time.
    static let keySdk: [UInt8] = hexBytes(Secrets.yumaSdkKeyHex)
    /// Fixed 16-byte nonce/IV used by the Yuma SDK. Injected at build time.
    static let nonceSdk: [UInt8] = hexBytes(Secrets.yumaSdkNonceHex)
}

/// Decodes a 32-char hex string to 16 bytes (empty input → empty array; caller validates).
func hexBytes(_ hex: String) -> [UInt8] {
    var out: [UInt8] = []
    var index = hex.startIndex
    while index < hex.endIndex {
        let next = hex.index(index, offsetBy: 2, limitedBy: hex.endIndex) ?? hex.endIndex
        guard let byte = UInt8(hex[index ..< next], radix: 16) else { return [] }
        out.append(byte)
        index = next
    }
    return out
}

enum IgsTlv {
    static let bmsPackVoltage: UInt8 = 0x04
    static let bmsPackCurrent: UInt8 = 0x05
    static let bmsTemperature: UInt8 = 0x06
    static let bmsStateOfCharge: UInt8 = 0x08
    static let bmsState: UInt8 = 0x11
    static let bmsThermalRunaway: UInt8 = 0x12
    static let mcsTemperature: UInt8 = 0x21
    static let remainingMileage: UInt8 = 0x22
    static let vehicleSpeed: UInt8 = 0x24
    static let odometer: UInt8 = 0x26
    static let mcuState: UInt8 = 0x2b
    static let operatingMode: UInt8 = 0x41
    static let gsmSignal: UInt8 = 0x69
    static let ignition: UInt8 = 0x75
    static let wheel: UInt8 = 0x76
    static let internalBatteryVoltage: UInt8 = 0x78
    static let externalBatteryVoltage: UInt8 = 0x79
    static let internalBatteryChargeStatus: UInt8 = 0x7a
}

let bmsStates = ["Standby", "Closing Fets", "Precharging", "Opening Fets", "Charge", "Drive", "Fault", "Critical Fault"]
let mcuStates = ["Off", "Initialize", "Ready", "Shutdown", "Fault", "Standby", "De-rated Performance", "ASC"]
let operatingModes = ["Park", "Ride", "Relocation", "Swap", "Fault"]

/// Tag, one-byte length, then value. A truncated entry ends the walk.
func walkTlv(_ bytes: [UInt8], _ visit: (UInt8, [UInt8]) -> Void) {
    var i = 0
    while i + 2 <= bytes.count {
        let tag = bytes[i]
        let len = Int(bytes[i + 1])
        if i + 2 + len > bytes.count { break }
        visit(tag, Array(bytes[(i + 2) ..< (i + 2 + len)]))
        i += 2 + len
    }
}

/// Derives the 13-byte CCM nonce from the peripheral MAC address: `mac ‖ mac ‖ 0x00`.
/// Accepts "ED:D6:F2:17:3E:40", "ED-D6-F2-17-3E-40", or the bare "EDD6F2173E40".
func makeNonce(_ bleId: String) throws -> [UInt8] {
    let clean = bleId.unicodeScalars.filter { $0.isASCII && $0.properties.isHexDigit }
    guard clean.count == 12 else {
        throw YcCryptoError.invalidHex(bleId)
    }
    var mac: [UInt8] = []
    var index = clean.startIndex
    while index < clean.endIndex {
        let next = clean.index(after: index)
        let pair = String(clean[index ... index]) + String(clean[next ... next])
        mac.append(UInt8(pair, radix: 16)!)
        index = clean.index(after: next)
    }
    return mac + mac + [0x00]
}
