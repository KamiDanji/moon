package dev.kamidanji.moon.core.backup

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The on-disk layout of a Moon backup, version 1. All numbers are big-endian.
 *
 * ```
 * offset  size  field
 *      0     8  magic "MOONBKUP"
 *      8     2  format version (1)
 *     10     1  key-derivation id (1 = PBKDF2-HMAC-SHA256)
 *     11     4  PBKDF2 iterations
 *     15    16  salt
 *     31    12  AES-GCM nonce
 *     43     n  AES-256-GCM ciphertext followed by the 16-byte tag
 * ```
 *
 * The first 43 bytes (the header) are authenticated as GCM associated data, so changing any of them makes
 * decryption fail. The plaintext is UTF-8 JSON (see [BackupPayload]).
 */
internal object BackupFormat {
    val MAGIC: ByteArray = "MOONBKUP".toByteArray(Charsets.US_ASCII)
    const val VERSION = 1
    const val KDF_PBKDF2_SHA256 = 1

    const val SALT_BYTES = 16
    const val NONCE_BYTES = 12
    const val TAG_BYTES = 16
    const val KEY_BYTES = 32
    const val HEADER_BYTES = 8 + 2 + 1 + 4 + SALT_BYTES + NONCE_BYTES

    /** What a new backup uses. */
    const val DEFAULT_ITERATIONS = 600_000

    /**
     * The iteration counts an import will run. The count comes from the file, so an unbounded value would let a
     * hostile file make the phone compute for hours; below the floor the key would be needlessly weak.
     */
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 2_000_000

    /** Largest file an import will read. */
    const val MAX_FILE_BYTES = 32 * 1024 * 1024

    class Header(val version: Int, val kdf: Int, val iterations: Int, val salt: ByteArray, val nonce: ByteArray)

    fun encodeHeader(iterations: Int, salt: ByteArray, nonce: ByteArray): ByteArray {
        require(salt.size == SALT_BYTES && nonce.size == NONCE_BYTES)
        return ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
            .put(MAGIC).putShort(VERSION.toShort()).put(KDF_PBKDF2_SHA256.toByte()).putInt(iterations).put(salt).put(nonce)
            .array()
    }

    /** Reads the header; the caller has already checked that [bytes] has at least [HEADER_BYTES] bytes and the magic. */
    fun decodeHeader(bytes: ByteArray): Header {
        val b = ByteBuffer.wrap(bytes, 0, HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        b.position(MAGIC.size)
        val version = b.short.toInt() and 0xFFFF
        val kdf = b.get().toInt() and 0xFF
        val iterations = b.int
        val salt = ByteArray(SALT_BYTES).also { b.get(it) }
        val nonce = ByteArray(NONCE_BYTES).also { b.get(it) }
        return Header(version, kdf, iterations, salt, nonce)
    }

    fun hasMagic(bytes: ByteArray): Boolean =
        bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }
}
