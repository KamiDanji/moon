package dev.kamidanji.moon.core.security.keystore

/**
 * Failures of the Keystore layer. Messages are fixed text: they never contain keys, PINs or blob bytes.
 * Callers must treat every one of these as "do not continue silently": the layer never regenerates a
 * missing or invalid key on its own.
 */
internal sealed class KeystoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The expected Keystore key does not exist (wiped, restored to another device, never created). */
internal class KeyMissingException(val alias: String) : KeystoreException("keystore key missing")

/** The key exists but can no longer be used (for example after biometric enrollment changed). */
internal class KeyInvalidatedException(cause: Throwable? = null) : KeystoreException("keystore key permanently invalidated", cause)

/** The key could not be loaded or used for another reason. */
internal class KeyUnusableException(cause: Throwable? = null) : KeystoreException("keystore key unusable", cause)

/** A biometric-bound key cannot be created now (no secure lock screen or no enrolled biometric). */
internal class BiometricKeyUnavailableException(cause: Throwable? = null) : KeystoreException("biometric key cannot be created", cause)

/** Authentication tag mismatch, wrong key, wrong purpose or tampered data. */
internal class UnwrapFailedException(cause: Throwable? = null) : KeystoreException("wrapped key could not be unwrapped", cause)
