package dev.kamidanji.moon.core.updater

import java.io.InputStream
import java.security.MessageDigest

/** SHA-256 helpers: checksum-file parsing and streaming verification. */
object Sha256 {
    private val line = Regex("""^([0-9a-fA-F]{64})(?:[ \t]+\*?(\S+))?$""")

    /**
     * Accepts `<hex>` or `<hex>  <file name>` (the `sha256sum` format) on exactly one non-blank line. If a file
     * name is present it must be [expectedFileName]. Returns the lowercase digest, or null if the file is not
     * trustworthy.
     */
    fun parseChecksumFile(text: String, expectedFileName: String): String? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size != 1) return null
        val m = line.matchEntire(lines.single()) ?: return null
        val name = m.groupValues[2]
        if (name.isNotEmpty() && name != expectedFileName) return null
        return m.groupValues[1].lowercase()
    }

    /** Streams [input] through SHA-256 and returns the lowercase hex digest. Does not close the stream. */
    fun digestHex(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            md.update(buffer, 0, n)
        }
        return md.digest().toHex()
    }

    fun digestHex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    /** Constant-time comparison of two hex digests (case-insensitive). */
    fun matches(expectedHex: String, actualHex: String): Boolean =
        MessageDigest.isEqual(expectedHex.lowercase().toByteArray(), actualHex.lowercase().toByteArray())

    fun hex(bytes: ByteArray): String = bytes.toHex()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
