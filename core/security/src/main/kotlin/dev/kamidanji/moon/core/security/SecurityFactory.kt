package dev.kamidanji.moon.core.security

import android.content.Context
import android.os.SystemClock
import dev.kamidanji.moon.core.security.keystore.AndroidThrottleClock
import dev.kamidanji.moon.core.security.keystore.KeyAliases
import dev.kamidanji.moon.core.security.keystore.KeystoreDatabaseKeyManager
import dev.kamidanji.moon.core.security.keystore.KeystoreKeys
import dev.kamidanji.moon.core.security.keystore.PinVerifier
import dev.kamidanji.moon.core.security.keystore.SecureFileStore
import dev.kamidanji.moon.core.security.pure.AttemptThrottle
import java.io.File

/**
 * Where Moon keeps its Keystore keys and records. The defaults are the production values.
 * Tests pass their own [keyPrefix] and [storeDirectory] so they never touch real keys.
 */
class SecurityConfig(
    val keyPrefix: String = "dev.kamidanji.moon",
    val storeDirectory: File? = null,
) {
    internal fun createStore(context: Context) = storeDirectory?.let(::SecureFileStore) ?: SecureFileStore(context)
    internal fun aliases() = KeyAliases(keyPrefix)
}

/**
 * Builds the key manager and works out its state from disk and the Keystore. Suspends because it does file
 * and Keystore I/O.
 *
 * @param existingData true if an encrypted database already exists. If it does but its key records do not,
 *   the manager reports [SecurityState.RecoveryRequired] instead of starting a new key.
 * @param eraseData deletes the encrypted database; called first by [DatabaseKeyManager.eraseAndReset].
 */
suspend fun createDatabaseKeyManager(
    context: Context,
    lockState: AppLockState,
    existingData: () -> Boolean,
    eraseData: suspend () -> Unit,
    config: SecurityConfig = SecurityConfig(),
): DatabaseKeyManager {
    val keys = KeystoreKeys(config.aliases())
    val manager = KeystoreDatabaseKeyManager(
        keys = keys,
        store = config.createStore(context),
        pinVerifier = PinVerifier(keys),
        throttle = AttemptThrottle(AndroidThrottleClock(context)),
        lockState = lockState,
        existingData = existingData,
        eraseData = eraseData,
        biometricAvailability = { biometricAvailability(context) },
    )
    manager.initialize()
    return manager
}

/** Monotonic milliseconds since boot (counts deep sleep). Used by auto-lock. */
fun elapsedRealtimeMillis(): Long = SystemClock.elapsedRealtime()
