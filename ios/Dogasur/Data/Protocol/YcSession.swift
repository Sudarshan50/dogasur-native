import Foundation

struct YcResponse {
    let packetType: UInt8
    let statusCode: String?
    let isSessionResponse: Bool
    let body: [UInt8]
    let ignition: Int?
    let wheel: Int?
    let telemetry: VehicleTelemetry?
}

enum YcSessionError: Error, Equatable {
    case crcMismatch
    case bodyTooShort
    case sessionKeyMissing
    case invalidPadding
}

/// Framing + session-key lifecycle for one YC lock conversation.
///
/// `msgLen(2) + payload + CRC(2)` is encrypted (CCM or CBC) and wrapped in
/// `msgStart ... msgEnd`. The lock's CCM responses carry no tag — they are pure
/// AES-CTR ciphertext (verified against a live response).
final class YcSession: @unchecked Sendable {
    private var sessionKey: [UInt8]
    private let nonce: [UInt8]
    private let mode: CryptoMode
    private let keyOverride: [UInt8]?

    init(bleId: String, mode: CryptoMode = .working, sessionKeyOverride: [UInt8]? = nil) throws {
        self.mode = mode
        self.keyOverride = sessionKeyOverride
        self.sessionKey = sessionKeyOverride ?? (mode.isK1 ? YC.keyYc : YC.keySdk)
        self.nonce = mode.isCcm ? try makeNonce(bleId) : YC.nonceSdk
    }

    func getSessionKey() -> [UInt8] { sessionKey }
    func getNonce() -> [UInt8] { nonce }

    /// Pads `message` to a multiple of 16 (zero-fill or PKCS#7).
    private func pad16(_ message: [UInt8], pkcs7: Bool) -> [UInt8] {
        let padLen = 16 - (message.count % 16)
        if pkcs7 {
            return message + [UInt8](repeating: UInt8(padLen), count: padLen)
        }
        let n = padLen == 16 ? 0 : padLen
        return message + [UInt8](repeating: 0, count: n)
    }

    /// Strips zero-fill or PKCS#7 padding added by `pad16`.
    private func stripPadding(_ data: [UInt8], pkcs7: Bool) throws -> [UInt8] {
        if !pkcs7 {
            if data.count >= 4 {
                let declaredLen = (Int(data[0]) << 8) | Int(data[1])
                let total = 2 + declaredLen + 2
                if total <= data.count {
                    return Array(data[0 ..< total])
                }
            }
            var out = data
            while let last = out.last, last == 0 { out.removeLast() }
            return out
        }
        guard let padLen = data.last, padLen >= 1, padLen <= 16, Int(padLen) <= data.count else {
            throw YcSessionError.invalidPadding
        }
        for i in (data.count - Int(padLen)) ..< data.count where data[i] != padLen {
            throw YcSessionError.invalidPadding
        }
        return Array(data[0 ..< (data.count - Int(padLen))])
    }

    func buildCommand(_ payload: [UInt8]) -> [UInt8] {
        let body = [YC.msgLen[0], UInt8(payload.count)] + payload
        let (hi, lo) = crc16(body)
        let message = body + [hi, lo]

        let encrypted: [UInt8]
        if mode.isCcm {
            encrypted = AesCcm.encrypt(key: sessionKey, nonce: nonce, aad: YC.aad, plaintext: message)
        } else {
            encrypted = AesCbc.encrypt(key: sessionKey, iv: nonce, plaintext: pad16(message, pkcs7: mode.usesPkcs7))
        }
        return YC.msgStart + encrypted + YC.msgEnd
    }

    /// Side-effect-free CRC check so `FrameReader` ignores `ED` bytes appearing inside ciphertext.
    func isValidResponseFrame(_ frame: [UInt8]) -> Bool {
        guard frame.count >= 7 else { return false }
        do {
            let encrypted = Array(frame[2 ..< (frame.count - 2)])
            let plaintext: [UInt8]
            if mode.isCcm {
                plaintext = AesCcm.ctrCrypt(key: sessionKey, nonce: nonce, data: encrypted)
            } else {
                plaintext = try stripPadding(AesCbc.decrypt(key: sessionKey, iv: nonce, ciphertext: encrypted), pkcs7: mode.usesPkcs7)
            }
            guard plaintext.count >= 5 else { return false }
            let body = Array(plaintext[0 ..< (plaintext.count - 2)])
            let (hi, lo) = crc16(body)
            return plaintext[plaintext.count - 2] == hi && plaintext[plaintext.count - 1] == lo
        } catch {
            return false
        }
    }

    /// A get-session-key response replaces the tail of the session key before returning.
    func parseResponse(_ frame: [UInt8]) throws -> YcResponse {
        let encrypted = Array(frame[2 ..< (frame.count - 2)])

        let plaintext: [UInt8]
        if mode.isCcm {
            plaintext = AesCcm.ctrCrypt(key: sessionKey, nonce: nonce, data: encrypted)
        } else {
            plaintext = try stripPadding(AesCbc.decrypt(key: sessionKey, iv: nonce, ciphertext: encrypted), pkcs7: mode.usesPkcs7)
        }

        guard plaintext.count >= 2 else { throw YcSessionError.crcMismatch }
        let body = Array(plaintext[0 ..< (plaintext.count - 2)])
        let (hi, lo) = crc16(body)
        guard plaintext[plaintext.count - 2] == hi, plaintext[plaintext.count - 1] == lo else {
            throw YcSessionError.crcMismatch
        }
        guard body.count >= 3 else { throw YcSessionError.bodyTooShort }

        let packetType = body[2]
        var statusCode: String? = nil
        if packetType == YC.packetTypeControlCommand {
            let status = body[3 ..< min(5, body.count)]
            if status.count == 2 {
                statusCode = String(bytes: status, encoding: .ascii)
            }
        }

        var isSessionResponse = false
        if packetType == YC.packetTypeGetSessionKey {
            isSessionResponse = true
            guard applySessionKey(body) else { throw YcSessionError.sessionKeyMissing }
        }

        var ignition: Int? = nil
        var wheel: Int? = nil
        var telemetry: VehicleTelemetry? = nil
        if packetType == YC.packetTypeGetStatus4 || packetType == YC.packetTypeGetStatus12 {
            if let status = parseStatusPacket(body) {
                ignition = status.ignition
                wheel = status.wheel
                if hasTelemetry(status.telemetry) { telemetry = status.telemetry }
            }
        }

        return YcResponse(
            packetType: packetType,
            statusCode: statusCode,
            isSessionResponse: isSessionResponse,
            body: body,
            ignition: ignition,
            wheel: wheel,
            telemetry: telemetry
        )
    }

    /// The payload after the 7-byte header is a TLV list. The value of tag
    /// `tlvSessionKey` (0x80) overwrites the last 4 bytes of the session key.
    private func applySessionKey(_ body: [UInt8]) -> Bool {
        guard body.count > 7 else { return false }
        var updated = false
        walkTlv(Array(body[7...])) { tag, value in
            if tag == YC.tlvSessionKey && value.count >= 4 {
                for j in 0 ..< 4 {
                    sessionKey[sessionKey.count - 1 - j] = value[value.count - 1 - j]
                }
                updated = true
            }
        }
        return updated
    }
}
