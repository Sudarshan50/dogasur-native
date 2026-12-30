import Foundation

enum ByteEncoding {
    /// Decodes a hex string into bytes (ignores non-hex separators).
    static func hexToBytes(_ value: String) throws -> [UInt8] {
        let clean = value.unicodeScalars.filter { $0.isASCII && $0.properties.isHexDigit }
        if clean.count % 2 != 0 {
            throw YcCryptoError.invalidHex(value)
        }
        var out: [UInt8] = []
        var index = clean.startIndex
        while index < clean.endIndex {
            let next = clean.index(after: index)
            let pair = String(clean[index ... index]) + String(clean[next ... next])
            out.append(UInt8(pair, radix: 16)!)
            index = clean.index(after: next)
        }
        return out
    }

    static func bytesToHex(_ bytes: [UInt8]) -> String {
        bytes.map { String(format: "%02x", $0) }.joined()
    }

    static func bytesToBase64(_ bytes: [UInt8]) -> String {
        Data(bytes).base64EncodedString()
    }

    static func base64ToBytes(_ value: String) -> [UInt8]? {
        guard let data = Data(base64Encoded: value) else { return nil }
        return [UInt8](data)
    }
}

enum YcCryptoError: Error, Equatable {
    case invalidHex(String)
}
