import Foundation

/// AES-CCM (RFC 3610) — the authenticated encryption used by the YC v2 session:
/// nonce length 13 bytes (L = 2), authentication tag 4 bytes, 12-byte AAD ("yulu_connect").
enum AesCcm {
    static let tagLen = 4

    private static func xor(_ a: [UInt8], _ b: [UInt8]) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: a.count)
        for i in 0 ..< a.count { out[i] = a[i] ^ b[i] }
        return out
    }

    /// Splits `data` into zero-padded 16-byte blocks.
    private static func toBlocks(_ data: [UInt8]) -> [[UInt8]] {
        var padded = data
        while padded.count % 16 != 0 { padded.append(0) }
        var blocks: [[UInt8]] = []
        for i in stride(from: 0, to: padded.count, by: 16) {
            blocks.append(Array(padded[i ..< i + 16]))
        }
        return blocks
    }

    /// B0 = flags || nonce || message-length (L bytes big-endian).
    private static func buildB0(nonce: [UInt8], messageLength: Int, hasAad: Bool) -> [UInt8] {
        let L = 15 - nonce.count
        let flags: UInt8 = (hasAad ? 0x40 : 0) | UInt8(((tagLen - 2) / 2) << 3) | UInt8(L - 1)
        var b0 = [flags] + nonce
        for i in stride(from: L - 1, through: 0, by: -1) {
            b0.append(UInt8((messageLength >> (8 * i)) & 0xff))
        }
        return b0
    }

    /// Counter block Ai = (L-1) || nonce || counter (L bytes big-endian).
    private static func buildCounterBlock(nonce: [UInt8], counter: Int) -> [UInt8] {
        let L = 15 - nonce.count
        var block = [UInt8(L - 1)] + nonce
        for i in stride(from: L - 1, through: 0, by: -1) {
            block.append(UInt8((counter >> (8 * i)) & 0xff))
        }
        return block
    }

    /// The ordered 16-byte blocks that feed the CBC-MAC. AAD length prefix is 2-byte big-endian.
    private static func macBlocks(aad: [UInt8], data: [UInt8], dataLength: Int) -> [[UInt8]] {
        var blocks: [[UInt8]] = []
        if !aad.isEmpty {
            blocks.append(contentsOf: toBlocks([UInt8((aad.count >> 8) & 0xff), UInt8(aad.count & 0xff)] + aad))
        }
        blocks.append(contentsOf: toBlocks(Array(data[0 ..< dataLength])))
        return blocks
    }

    /// CBC-MAC over B0 || AAD || data.
    private static func computeMac(key: [UInt8], nonce: [UInt8], aad: [UInt8], data: [UInt8], dataLength: Int) -> [UInt8] {
        let b0 = buildB0(nonce: nonce, messageLength: dataLength, hasAad: !aad.isEmpty)
        var mac = AesCore.encryptBlock(b0, key: key)
        for block in macBlocks(aad: aad, data: data, dataLength: dataLength) {
            mac = AesCore.encryptBlock(xor(mac, block), key: key)
        }
        return mac
    }

    /// Applies the AES-CTR keystream (counter blocks 1..n) to `data`.
    ///
    /// The same CTR core CCM uses for the message body, without the CBC-MAC tag. The YC v2
    /// lock encrypts its *responses* this way — pure CTR ciphertext, no tag. CTR is symmetric,
    /// so this encrypts and decrypts.
    static func ctrCrypt(key: [UInt8], nonce: [UInt8], data: [UInt8]) -> [UInt8] {
        var out: [UInt8] = []
        var remaining = data.count
        let blocks = toBlocks(data)
        for i in 0 ..< blocks.count {
            let keystream = AesCore.encryptBlock(buildCounterBlock(nonce: nonce, counter: i + 1), key: key)
            let take = min(16, remaining)
            out.append(contentsOf: xor(blocks[i], keystream).prefix(take))
            remaining -= take
        }
        return out
    }

    /// Encrypts `plaintext`, returning `ciphertext || tag`.
    static func encrypt(key: [UInt8], nonce: [UInt8], aad: [UInt8], plaintext: [UInt8]) -> [UInt8] {
        let mac = computeMac(key: key, nonce: nonce, aad: aad, data: plaintext, dataLength: plaintext.count)
        let s0 = AesCore.encryptBlock(buildCounterBlock(nonce: nonce, counter: 0), key: key)
        let tag = Array(xor(mac, s0).prefix(tagLen))

        var ciphertext: [UInt8] = []
        var remaining = plaintext.count
        let blocks = toBlocks(plaintext)
        for i in 0 ..< blocks.count {
            let keystream = AesCore.encryptBlock(buildCounterBlock(nonce: nonce, counter: i + 1), key: key)
            let take = min(16, remaining)
            ciphertext.append(contentsOf: xor(blocks[i], keystream).prefix(take))
            remaining -= take
        }
        return ciphertext + tag
    }
}
