package dev.kamidanji.moon.core.security.keystore

import android.os.SystemClock
import dev.kamidanji.moon.core.security.pure.Pbkdf2Calibration
import dev.kamidanji.moon.core.security.pure.PinVerifierRecord
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Computes and checks PIN verifiers:
 *
 *     verifier = HMAC-SHA256( keystorePepper, PBKDF2-HMAC-SHA256(pin, salt, iterations) )
 *
 * The PBKDF2 work factor makes each guess slow; the Keystore pepper means the verifier cannot be
 * attacked offline at all without the device's Keystore. Verification always uses the iteration count
 * and salt stored in the [PinVerifierRecord]. This is an access check, **not** a database key: nothing
 * derived here is ever used to encrypt data.
 */
internal open class PinVerifier(
    private val keys: KeystoreKeys,
    private val random: SecureRandom = SecureRandom(),
) {
    /** New record with a fresh random salt. Use a new record for every PIN set or change. */
    open fun create(pin: CharArray, iterations: Int, salt: ByteArray = ByteArray(SALT_BYTES).also(random::nextBytes)): PinVerifierRecord {
        require(pin.isNotEmpty()) { "pin must not be empty" }
        return PinVerifierRecord(iterations, salt, compute(pin, salt, iterations))
    }

    /** Constant-time comparison against the stored record, using the record's own parameters. */
    open fun verify(pin: CharArray, record: PinVerifierRecord): Boolean {
        if (pin.isEmpty()) return false // PBKDF2 rejects empty passwords; an empty PIN is simply incorrect
        val candidate = compute(pin, record.salt, record.iterations)
        return try {
            MessageDigest.isEqual(candidate, record.verifier)
        } finally {
            candidate.fill(0)
        }
    }

    /** Measures PBKDF2 on this device and returns the iteration count that takes about 250 ms. */
    open fun calibrateIterations(): Int {
        val probePin = CharArray(PROBE_PIN_LENGTH) { '7' }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        derive(probePin, salt, WARMUP_ITERATIONS).fill(0) // let the JIT and CPU governor warm up
        return Pbkdf2Calibration.calibrate { iterations ->
            val start = SystemClock.elapsedRealtime()
            derive(probePin, salt, iterations).fill(0)
            SystemClock.elapsedRealtime() - start
        }
    }

    private fun compute(pin: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val derived = derive(pin, salt, iterations)
        try {
            val mac = Mac.getInstance(HMAC).apply { init(keys.pepperKey()) } // throws KeyMissingException, never regenerates
            return mac.doFinal(derived)
        } catch (e: GeneralSecurityException) {
            throw KeyUnusableException(e)
        } finally {
            derived.fill(0)
        }
    }

    private fun derive(pin: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin, salt, iterations, DERIVED_BITS)
        try {
            return SecretKeyFactory.getInstance(PBKDF2).generateSecret(spec).encoded
        } catch (e: GeneralSecurityException) {
            throw KeyUnusableException(e)
        } finally {
            spec.clearPassword()
        }
    }

    companion object {
        const val SALT_BYTES = 16
        private const val DERIVED_BITS = 256
        private const val PBKDF2 = "PBKDF2withHmacSHA256"
        private const val HMAC = "HmacSHA256"
        private const val WARMUP_ITERATIONS = 20_000
        private const val PROBE_PIN_LENGTH = 8
    }
}
