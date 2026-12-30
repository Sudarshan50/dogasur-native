import Foundation

/// AES-128-CBC block-mode helpers (NoPadding) for the YC "SDK" crypto path.
/// Input must be 16-byte aligned; callers pad themselves (zero or PKCS#7).
enum AesCbc {
    static func encrypt(key: [UInt8], iv: [UInt8], plaintext: [UInt8]) -> [UInt8] {
        precondition(plaintext.count % 16 == 0 && iv.count == 16)
        var out: [UInt8] = []
        var previous = iv
        for i in stride(from: 0, to: plaintext.count, by: 16) {
            var block = [UInt8](repeating: 0, count: 16)
            for j in 0 ..< 16 { block[j] = plaintext[i + j] ^ previous[j] }
            let encrypted = AesCore.encryptBlock(block, key: key)
            out.append(contentsOf: encrypted)
            previous = encrypted
        }
        return out
    }

    static func decrypt(key: [UInt8], iv: [UInt8], ciphertext: [UInt8]) -> [UInt8] {
        precondition(ciphertext.count % 16 == 0 && iv.count == 16)
        var out: [UInt8] = []
        var previous = iv
        for i in stride(from: 0, to: ciphertext.count, by: 16) {
            let block = Array(ciphertext[i ..< i + 16])
            let decrypted = AesCore.decryptBlock(block, key: key)
            for j in 0 ..< 16 { out.append(decrypted[j] ^ previous[j]) }
            previous = block
        }
        return out
    }
}
