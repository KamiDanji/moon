package dev.kamidanji.moon.core.backup

import dev.kamidanji.moon.domain.cycle.CycleDay
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** What opening a backup produced. Wrong password and a modified file are deliberately not told apart. */
sealed interface BackupOpenResult {
    class Opened(val days: List<CycleDay>) : BackupOpenResult

    /** Not a Moon backup at all (wrong magic, or too short to be one). */
    data object NotABackup : BackupOpenResult

    /** A Moon backup made by a newer version of the format than this app understands. */
    data class UnsupportedVersion(val version: Int) : BackupOpenResult

    /** Larger than any backup Moon makes. Not read. */
    data object TooLarge : BackupOpenResult

    /** The header is invalid (unknown key derivation, iteration count outside the accepted range, truncated). */
    data object Damaged : BackupOpenResult

    /** Wrong password, or the file was changed after it was written. */
    data object WrongPasswordOrDamaged : BackupOpenResult

    /** Decrypted fine, but the contents are not an acceptable set of days. Nothing was returned. */
    data class InvalidContent(val reason: InvalidReason) : BackupOpenResult
}

/** Limits other modules need to know about; the format itself is internal. */
object BackupLimits {
    /** Largest backup file Moon will read. */
    const val MAX_FILE_BYTES = BackupFormat.MAX_FILE_BYTES
}

/** Supplies random bytes; a test can make it deterministic. */
fun interface RandomBytes {
    fun fill(target: ByteArray)

    companion object {
        val Secure: RandomBytes = SecureRandom().let { r -> RandomBytes { r.nextBytes(it) } }
    }
}

/**
 * Encrypts and decrypts Moon backups (see [BackupFormat]): AES-256-GCM, key from the password with PBKDF2-HMAC-SHA256.
 * Pure JVM, no storage, no Android.
 */
class BackupCodec(
    private val random: RandomBytes = RandomBytes.Secure,
    private val iterations: Int = BackupFormat.DEFAULT_ITERATIONS,
) {
    init {
        require(iterations in BackupFormat.MIN_ITERATIONS..BackupFormat.MAX_ITERATIONS) { "iterations out of range" }
    }

    /** Encrypts [days] under [password]. The caller owns [password] and must zero it afterwards. */
    fun encrypt(days: List<CycleDay>, password: CharArray): ByteArray = encryptPlaintext(BackupPayload.encode(days), password)

    /** Encrypts already-encoded plaintext and zeroes it. Separate so tests can seal deliberately invalid payloads. */
    internal fun encryptPlaintext(plain: ByteArray, password: CharArray): ByteArray {
        require(password.isNotEmpty()) { "empty password" }
        val salt = ByteArray(BackupFormat.SALT_BYTES).also(random::fill)
        val nonce = ByteArray(BackupFormat.NONCE_BYTES).also(random::fill)
        val header = BackupFormat.encodeHeader(iterations, salt, nonce)
        val key = deriveKey(password, salt, iterations)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(BackupFormat.TAG_BYTES * 8, nonce))
            cipher.updateAAD(header)
            return header + cipher.doFinal(plain)
        } finally {
            key.fill(0)
            plain.fill(0)
        }
    }

    /** Opens [file] with [password]. Returns nothing but a result; never throws for bad input. */
    fun open(file: ByteArray, password: CharArray): BackupOpenResult {
        if (file.size > BackupFormat.MAX_FILE_BYTES) return BackupOpenResult.TooLarge
        if (!BackupFormat.hasMagic(file)) return BackupOpenResult.NotABackup
        if (file.size < BackupFormat.HEADER_BYTES + BackupFormat.TAG_BYTES) return BackupOpenResult.Damaged
        val header = BackupFormat.decodeHeader(file)
        if (header.version != BackupFormat.VERSION) return BackupOpenResult.UnsupportedVersion(header.version)
        if (header.kdf != BackupFormat.KDF_PBKDF2_SHA256) return BackupOpenResult.Damaged
        // Checked before any key derivation: the count is attacker-controlled.
        if (header.iterations !in BackupFormat.MIN_ITERATIONS..BackupFormat.MAX_ITERATIONS) return BackupOpenResult.Damaged
        if (password.isEmpty()) return BackupOpenResult.WrongPasswordOrDamaged

        val key = deriveKey(password, header.salt, header.iterations)
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(BackupFormat.TAG_BYTES * 8, header.nonce))
            cipher.updateAAD(file, 0, BackupFormat.HEADER_BYTES)
            cipher.doFinal(file, BackupFormat.HEADER_BYTES, file.size - BackupFormat.HEADER_BYTES)
        } catch (_: AEADBadTagException) {
            return BackupOpenResult.WrongPasswordOrDamaged
        } catch (_: GeneralSecurityException) {
            return BackupOpenResult.WrongPasswordOrDamaged
        } finally {
            key.fill(0)
        }
        try {
            return when (val decoded = BackupPayload.decode(plain)) {
                is BackupPayload.DecodeResult.Valid -> BackupOpenResult.Opened(decoded.days)
                is BackupPayload.DecodeResult.Invalid -> BackupOpenResult.InvalidContent(decoded.reason)
            }
        } finally {
            plain.fill(0)
        }
    }

    internal companion object {
        /**
         * PBKDF2-HMAC-SHA256 over the password normalised to NFKC, so the same password typed on a different keyboard
         * (composed or decomposed accents) opens the same file. Normalising makes one short-lived String copy that
         * cannot be wiped; the password is no more exposed than it already is in the text field.
         */
        fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
            val normalised = Normalizer.normalize(String(password), Normalizer.Form.NFKC).toCharArray()
            val spec = PBEKeySpec(normalised, salt, iterations, BackupFormat.KEY_BYTES * 8)
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
                normalised.fill('\u0000')
            }
        }
    }
}
