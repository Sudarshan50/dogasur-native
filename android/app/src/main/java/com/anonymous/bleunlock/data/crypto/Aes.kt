package com.anonymous.bleunlock.data.crypto

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

fun ByteArray.toHex(): String {
    val out = StringBuilder(size * 2)
    for (byte in this) {
        out.append(((byte.toInt() shr 4) and 0xf).toString(16))
        out.append((byte.toInt() and 0xf).toString(16))
    }
    return out.toString()
}

/** Decodes a hex string into bytes (ignores non-hex separators). */
fun hexToBytes(value: String): ByteArray {
    val clean = value.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    require(clean.length % 2 == 0) { "Invalid hex string (odd length): \"$value\"" }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** Raw AES-128 block cipher (single 16-byte block encrypt) via ECB/NoPadding. */
fun aesBlockEncrypt(block: ByteArray, key: ByteArray): ByteArray {
    require(block.size == 16 && key.size == 16)
    val cipher = Cipher.getInstance("AES/ECB/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
    return cipher.doFinal(block)
}

/** Encrypts a 16-byte-aligned `plaintext` with AES-128-CBC (NoPadding). */
fun aesCbcCrypt(key: ByteArray, iv: ByteArray, data: ByteArray, encrypt: Boolean): ByteArray {
    require(data.size % 16 == 0) { "AES-CBC input must be 16-byte aligned, got ${data.size}" }
    val cipher = Cipher.getInstance("AES/CBC/NoPadding")
    cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    return cipher.doFinal(data)
}

private const val CCM_TAG_LEN = 4

private fun xor(a: ByteArray, b: ByteArray): ByteArray = ByteArray(a.size) { i -> (a[i].toInt() xor b[i].toInt()).toByte() }

/** Splits `data` into zero-padded 16-byte blocks. */
private fun toBlocks(data: ByteArray): List<ByteArray> {
    val count = (data.size + 15) / 16
    return (0 until count).map { i ->
        val block = ByteArray(16)
        val start = i * 16
        val take = minOf(16, data.size - start)
        System.arraycopy(data, start, block, 0, take)
        block
    }
}

/** B0 = flags || nonce || message-length (L bytes big-endian). */
private fun buildB0(nonce: ByteArray, messageLength: Int, hasAad: Boolean): ByteArray {
    val l = 15 - nonce.size
    val flags = (if (hasAad) 0x40 else 0) or (((CCM_TAG_LEN - 2) / 2) shl 3) or (l - 1)
    val b0 = ByteArray(1 + nonce.size + l)
    b0[0] = flags.toByte()
    System.arraycopy(nonce, 0, b0, 1, nonce.size)
    for (i in l - 1 downTo 0) {
        b0[1 + nonce.size + (l - 1 - i)] = ((messageLength ushr (8 * i)) and 0xff).toByte()
    }
    return b0
}

/** Counter block Ai = (L-1) || nonce || counter (L bytes big-endian). */
private fun buildCounterBlock(nonce: ByteArray, counter: Int): ByteArray {
    val l = 15 - nonce.size
    val block = ByteArray(1 + nonce.size + l)
    block[0] = (l - 1).toByte()
    System.arraycopy(nonce, 0, block, 1, nonce.size)
    for (i in l - 1 downTo 0) {
        block[1 + nonce.size + (l - 1 - i)] = ((counter ushr (8 * i)) and 0xff).toByte()
    }
    return block
}

/** Computes the CBC-MAC over B0 || AAD || data (RFC 3610 §2). */
private fun computeMac(key: ByteArray, nonce: ByteArray, aad: ByteArray, data: ByteArray): ByteArray {
    val blocks = mutableListOf<ByteArray>()
    blocks.add(buildB0(nonce, data.size, aad.isNotEmpty()))
    if (aad.isNotEmpty()) {
        // AAD length prefix is 2-byte big-endian (aad.size < 0xFF00 here).
        val prefixed = ByteArray(2 + aad.size)
        prefixed[0] = ((aad.size ushr 8) and 0xff).toByte()
        prefixed[1] = (aad.size and 0xff).toByte()
        System.arraycopy(aad, 0, prefixed, 2, aad.size)
        blocks.addAll(toBlocks(prefixed))
    }
    blocks.addAll(toBlocks(data))

    var mac = ByteArray(16)
    for (block in blocks) {
        mac = aesBlockEncrypt(xor(mac, block), key)
    }
    return mac
}

private fun ByteArrayListAddAll(out: MutableList<Byte>, bytes: ByteArray, take: Int) {
    for (i in 0 until take) out.add(bytes[i])
}

/**
 * Applies the AES-CTR keystream (counter blocks 1..n) to `data`.
 *
 * The YC v2 lock encrypts its *responses* as pure CTR ciphertext (no CCM tag).
 * CTR is symmetric, so the same function encrypts and decrypts.
 */
fun aesCtrCrypt(key: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
    val out = ArrayList<Byte>(data.size)
    var remaining = data.size
    for ((i, block) in toBlocks(data).withIndex()) {
        val keystream = aesBlockEncrypt(buildCounterBlock(nonce, i + 1), key)
        val take = minOf(16, remaining)
        ByteArrayListAddAll(out, xor(block, keystream), take)
        remaining -= take
    }
    return out.toByteArray()
}

/**
 * AES-CCM (RFC 3610) encrypt with a 13-byte nonce (L=2) and 4-byte tag, as used
 * for commands toward the lock. Returns `ciphertext || tag`.
 */
fun aesCcmEncrypt(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
    val mac = computeMac(key, nonce, aad, plaintext)
    val s0 = aesBlockEncrypt(buildCounterBlock(nonce, 0), key)
    val tag = xor(mac, s0).copyOf(CCM_TAG_LEN)
    return aesCtrCrypt(key, nonce, plaintext) + tag
}
