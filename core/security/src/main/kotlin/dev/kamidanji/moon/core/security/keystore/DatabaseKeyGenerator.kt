package dev.kamidanji.moon.core.security.keystore

import java.security.SecureRandom

/** Generates the database encryption key: 256 random bits from the platform CSPRNG. Never derived from a PIN. */
internal class DatabaseKeyGenerator(private val random: SecureRandom = SecureRandom()) {
    /** The caller owns the array and must wipe it once it has been wrapped. */
    fun generate(): ByteArray = ByteArray(KEY_BYTES).also(random::nextBytes)

    companion object {
        const val KEY_BYTES = 32
    }
}
