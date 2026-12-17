package dev.kamidanji.moon.core.security.keystore

import dev.kamidanji.moon.core.common.DatabaseLockedException
import dev.kamidanji.moon.core.security.AppLockState
import dev.kamidanji.moon.core.security.BiometricAuthOutcome
import dev.kamidanji.moon.core.security.BiometricAuthorizer
import dev.kamidanji.moon.core.security.BiometricAvailability
import dev.kamidanji.moon.core.security.BiometricEnableResult
import dev.kamidanji.moon.core.security.BiometricPinResetResult
import dev.kamidanji.moon.core.security.BiometricStatus
import dev.kamidanji.moon.core.security.BiometricUnlockResult
import dev.kamidanji.moon.core.security.DatabaseKeyManager
import dev.kamidanji.moon.core.security.PinChangeResult
import dev.kamidanji.moon.core.security.PinRules
import dev.kamidanji.moon.core.security.ProvisionResult
import dev.kamidanji.moon.core.security.RecoveryReason
import dev.kamidanji.moon.core.security.ResetResult
import dev.kamidanji.moon.core.security.SecurityState
import dev.kamidanji.moon.core.security.UnlockResult
import dev.kamidanji.moon.core.security.pure.AttemptThrottle
import dev.kamidanji.moon.core.security.pure.BlobFormatException
import dev.kamidanji.moon.core.security.pure.ThrottleDecision
import dev.kamidanji.moon.core.security.pure.ThrottleState
import dev.kamidanji.moon.core.security.pure.ThrottleStateCodec
import dev.kamidanji.moon.core.security.pure.WrapPurpose
import dev.kamidanji.moon.core.security.pure.WrappedKeyBlob
import dev.kamidanji.moon.core.security.pure.PinVerifierRecord
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The Keystore-backed [DatabaseKeyManager].
 *
 * Storage layout: `db-key.pin.v1` (database key wrapped by the Keystore PIN-wrapping key),
 * `pin-verifier.v1` (PBKDF2 + Keystore-pepper verifier) and `throttle.v1`.
 * The wrapped-key file is written **last** during setup and is the commit marker: if it exists, setup
 * completed. State is derived from what is on disk and in the Keystore, never from a flag.
 *
 * Invariants:
 *  - the PIN never becomes, or contributes to, the database key;
 *  - a missing or unusable key is never regenerated except through [eraseAndReset];
 *  - every PIN attempt is counted and persisted *before* it is checked, so killing the process
 *    mid-check cannot avoid the count;
 *  - all state-changing operations are serialised by one mutex so attempts cannot race the throttle.
 */
internal class KeystoreDatabaseKeyManager(
    private val keys: KeystoreKeys,
    private val store: SecureFileStore,
    private val pinVerifier: PinVerifier,
    private val throttle: AttemptThrottle,
    private val lockState: AppLockState,
    private val existingData: () -> Boolean,
    private val eraseData: suspend () -> Unit,
    private val biometricAvailability: () -> BiometricAvailability,
    private val iterationsProvider: () -> Int = pinVerifier::calibrateIterations,
    private val keyGenerator: DatabaseKeyGenerator = DatabaseKeyGenerator(),
    private val wrapper: DatabaseKeyWrapper = DatabaseKeyWrapper(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : DatabaseKeyManager {

    private val holder = KeyHolder()
    private val mutex = Mutex()
    private val lockGeneration = AtomicInteger(0)

    /** True only in the session unlocked by a biometric, until used once or locked. Allows a PIN reset without the old PIN. */
    @Volatile private var pinResetGrant = false
    private val _state = MutableStateFlow<SecurityState>(SecurityState.Uninitialized)
    override val state: StateFlow<SecurityState> = _state.asStateFlow()

    /** Reads disk and Keystore to establish the state. Call once before use. */
    suspend fun initialize() = withContext(dispatcher) {
        mutex.withLock { _state.value = detectState() }
    }

    override fun getDatabaseKey(): ByteArray = holder.copy() ?: throw DatabaseLockedException()

    override fun lock() {
        lockGeneration.incrementAndGet() // also interrupts any unlock that is mid-flight
        holder.clear()
        pinResetGrant = false
        _state.update { if (it == SecurityState.Unlocked) SecurityState.Locked else it }
        lockState.lock()
    }

    // ------------------------------------------------------------------ provisioning

    override suspend fun provision(pin: CharArray): ProvisionResult = withContext(dispatcher) {
        mutex.withLock {
            if (_state.value != SecurityState.Uninitialized) return@withLock ProvisionResult.NotAvailable
            PinRules.validate(pin)?.let { return@withLock ProvisionResult.InvalidPin(it) }

            val databaseKey = keyGenerator.generate()
            try {
                // State is Uninitialized, so no committed key and no database exist: anything found now is
                // debris from an aborted setup and is safe to remove.
                wipeSecurityRecordsAndKeys()
                keys.createPinWrapKey()
                keys.createPepperKey()
                val record = pinVerifier.create(pin, iterationsProvider())
                val blob = wrapper.wrap(keys.pinWrapKey(), databaseKey, WrapPurpose.Pin)
                store.write(StoreFile.PinVerifier, record.encode())
                store.write(StoreFile.PinWrappedKey, blob.encode()) // commit marker, written last
                holder.set(databaseKey.copyOf())
                _state.value = SecurityState.Unlocked
                lockState.markUnlocked()
                ProvisionResult.Success
            } catch (e: CancellationException) {
                rollbackProvisioning()
                throw e
            } catch (e: Exception) {
                rollbackProvisioning()
                ProvisionResult.Failed
            } finally {
                databaseKey.fill(0)
            }
        }
    }

    private fun rollbackProvisioning() {
        holder.clear()
        runCatching { wipeSecurityRecordsAndKeys() }
        _state.value = SecurityState.Uninitialized
        lockState.lock()
    }

    // ------------------------------------------------------------------ unlock

    override suspend fun unlockWithPin(pin: CharArray): UnlockResult = withContext(dispatcher) {
        mutex.withLock {
            when (val s = _state.value) {
                SecurityState.Unlocked -> return@withLock UnlockResult.Success
                SecurityState.Uninitialized -> return@withLock UnlockResult.NotProvisioned
                is SecurityState.RecoveryRequired -> return@withLock UnlockResult.RecoveryRequired(s.reason)
                SecurityState.Locked -> Unit
            }
            val generation = lockGeneration.get()
            try {
                when (val attempt = checkPin(pin)) {
                    is PinCheck.Rejected -> attempt.result
                    is PinCheck.Recovery -> recovery(attempt.reason).let { UnlockResult.RecoveryRequired(attempt.reason) }
                    is PinCheck.Accepted -> {
                        val databaseKey = unwrapDatabaseKey() ?: return@withLock UnlockResult.RecoveryRequired(currentRecoveryReason())
                        if (lockGeneration.get() != generation) { // lock() was called while we were verifying
                            databaseKey.fill(0)
                            return@withLock UnlockResult.Error
                        }
                        saveThrottle(throttle.recordSuccess())
                        holder.set(databaseKey)
                        _state.value = SecurityState.Unlocked
                        lockState.markUnlocked()
                        UnlockResult.Success
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                UnlockResult.Error
            }
        }
    }

    // ------------------------------------------------------------------ PIN change

    override suspend fun changePin(currentPin: CharArray, newPin: CharArray): PinChangeResult = withContext(dispatcher) {
        mutex.withLock {
            when (val s = _state.value) {
                SecurityState.Unlocked -> Unit
                is SecurityState.RecoveryRequired -> return@withLock PinChangeResult.RecoveryRequired(s.reason)
                else -> return@withLock PinChangeResult.NotUnlocked
            }
            PinRules.validate(newPin)?.let { return@withLock PinChangeResult.InvalidNewPin(it) }
            try {
                when (val attempt = checkPin(currentPin)) {
                    is PinCheck.Rejected -> when (val r = attempt.result) {
                        is UnlockResult.Incorrect -> PinChangeResult.CurrentPinIncorrect(r.attemptsBeforeLockout)
                        is UnlockResult.LockedOut -> PinChangeResult.LockedOut(r.retryAfterMillis)
                        else -> PinChangeResult.Error
                    }
                    is PinCheck.Recovery -> { recovery(attempt.reason); PinChangeResult.RecoveryRequired(attempt.reason) }
                    is PinCheck.Accepted -> {
                        // Fresh salt and a freshly calibrated iteration count. Database key and wrapped blob stay as they are.
                        val record = pinVerifier.create(newPin, iterationsProvider())
                        store.write(StoreFile.PinVerifier, record.encode())
                        saveThrottle(throttle.recordSuccess())
                        PinChangeResult.Success
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PinChangeResult.Error
            }
        }
    }

    // ------------------------------------------------------------------ biometric path
    //
    // Independent of the PIN path: separate Keystore key, separate wrapped copy of the same database key.
    // The mutex is NOT held while the prompt is on screen, so PIN entry and lock() keep working; state and the
    // lock generation are re-checked when the prompt returns.

    override suspend fun biometricStatus(): BiometricStatus = withContext(dispatcher) {
        mutex.withLock {
            val blobExists = runCatching { store.read(StoreFile.BiometricWrappedKey) != null }.getOrDefault(false)
            val keyExists = runCatching { keys.contains(keys.aliases.biometricWrap) }.getOrDefault(false)
            when {
                blobExists && keyExists -> BiometricStatus.Enabled
                blobExists || keyExists -> { removeBiometric(); BiometricStatus.NotEnabled(biometricAvailability()) } // half-finished or invalidated
                else -> BiometricStatus.NotEnabled(biometricAvailability())
            }
        }
    }

    private sealed interface Prepared<out T> {
        class Ready<T>(val value: T, val cipher: Cipher, val generation: Int) : Prepared<T>
        class Done(val result: Any) : Prepared<Nothing>
    }

    override suspend fun enableBiometric(authorizer: BiometricAuthorizer): BiometricEnableResult = withContext(dispatcher) {
        val prepared: Prepared<Unit> = mutex.withLock {
            if (_state.value != SecurityState.Unlocked) return@withLock Prepared.Done(BiometricEnableResult.NotUnlocked)
            val availability = biometricAvailability()
            if (availability != BiometricAvailability.Available) return@withLock Prepared.Done(BiometricEnableResult.Unavailable(availability))
            try {
                removeBiometric() // clears debris from an earlier aborted attempt
                keys.createBiometricWrapKey()
                Prepared.Ready(Unit, wrapper.newWrapCipher(keys.biometricWrapKey()), lockGeneration.get())
            } catch (e: BiometricKeyUnavailableException) {
                runCatching { removeBiometric() }
                Prepared.Done(BiometricEnableResult.Unavailable(BiometricAvailability.NoneEnrolled))
            } catch (e: Exception) {
                runCatching { removeBiometric() }
                Prepared.Done(BiometricEnableResult.Failed)
            }
        }
        if (prepared is Prepared.Done) return@withContext prepared.result as BiometricEnableResult
        prepared as Prepared.Ready

        val outcome = try {
            authorizer.authorize(prepared.cipher)
        } catch (e: Throwable) {
            runCatching { removeBiometric() }
            throw e
        }

        mutex.withLock {
            fun abort(result: BiometricEnableResult): BiometricEnableResult {
                runCatching { removeBiometric() }
                return result
            }
            when (outcome) {
                BiometricAuthOutcome.Cancelled -> abort(BiometricEnableResult.Cancelled)
                BiometricAuthOutcome.SystemLockout -> abort(BiometricEnableResult.SystemLockout)
                is BiometricAuthOutcome.Error -> abort(BiometricEnableResult.Failed)
                is BiometricAuthOutcome.Authenticated -> {
                    if (_state.value != SecurityState.Unlocked || lockGeneration.get() != prepared.generation) {
                        return@withLock abort(BiometricEnableResult.NotUnlocked)
                    }
                    val databaseKey = holder.copy() ?: return@withLock abort(BiometricEnableResult.NotUnlocked)
                    try {
                        val blob = wrapper.finishWrap(outcome.cipher, databaseKey, WrapPurpose.Biometric)
                        store.write(StoreFile.BiometricWrappedKey, blob.encode()) // the file is the commit marker
                        BiometricEnableResult.Success
                    } catch (e: Exception) {
                        abort(BiometricEnableResult.Failed)
                    } finally {
                        databaseKey.fill(0)
                    }
                }
            }
        }
    }

    override suspend fun disableBiometric() = withContext(dispatcher) {
        mutex.withLock { runCatching { removeBiometric() }; Unit }
    }

    override suspend fun unlockWithBiometric(authorizer: BiometricAuthorizer): BiometricUnlockResult = withContext(dispatcher) {
        class Ready(val blob: WrappedKeyBlob, val cipher: Cipher, val generation: Int)
        val prepared: Any = mutex.withLock {
            when (val s = _state.value) {
                SecurityState.Unlocked -> return@withLock BiometricUnlockResult.NotLocked
                SecurityState.Uninitialized -> return@withLock BiometricUnlockResult.NotEnabled
                is SecurityState.RecoveryRequired -> return@withLock BiometricUnlockResult.RecoveryRequired(s.reason)
                SecurityState.Locked -> Unit
            }
            try {
                val bytes = store.read(StoreFile.BiometricWrappedKey) ?: return@withLock BiometricUnlockResult.NotEnabled
                val blob = WrappedKeyBlob.decode(bytes)
                if (!keys.contains(keys.aliases.biometricWrap)) {
                    removeBiometric()
                    return@withLock BiometricUnlockResult.BiometricsChanged
                }
                Ready(blob, wrapper.newUnwrapCipher(keys.biometricWrapKey(), blob), lockGeneration.get())
            } catch (e: BlobFormatException) {
                runCatching { removeBiometric() } // a damaged biometric copy only disables biometrics; the PIN path is separate
                BiometricUnlockResult.Error
            } catch (e: KeyInvalidatedException) {
                runCatching { removeBiometric() }
                BiometricUnlockResult.BiometricsChanged
            } catch (e: KeystoreException) {
                BiometricUnlockResult.Error
            } catch (e: IOException) {
                BiometricUnlockResult.Error
            }
        }
        if (prepared is BiometricUnlockResult) return@withContext prepared
        prepared as Ready

        val outcome = authorizer.authorize(prepared.cipher)

        mutex.withLock {
            when (outcome) {
                BiometricAuthOutcome.Cancelled -> BiometricUnlockResult.Cancelled
                BiometricAuthOutcome.SystemLockout -> BiometricUnlockResult.SystemLockout
                is BiometricAuthOutcome.Error -> BiometricUnlockResult.Error
                is BiometricAuthOutcome.Authenticated -> {
                    if (_state.value != SecurityState.Locked || lockGeneration.get() != prepared.generation) {
                        return@withLock BiometricUnlockResult.Error // locked again, or the PIN got there first
                    }
                    val databaseKey = try {
                        wrapper.finishUnwrap(outcome.cipher, prepared.blob, WrapPurpose.Biometric)
                    } catch (e: KeystoreException) {
                        runCatching { removeBiometric() }
                        return@withLock BiometricUnlockResult.Error
                    }
                    holder.set(databaseKey)
                    pinResetGrant = true
                    _state.value = SecurityState.Unlocked
                    lockState.markUnlocked()
                    BiometricUnlockResult.Success
                }
            }
        }
    }

    override suspend fun resetPinAfterBiometricUnlock(newPin: CharArray): BiometricPinResetResult = withContext(dispatcher) {
        mutex.withLock {
            if (!pinResetGrant || _state.value != SecurityState.Unlocked) return@withLock BiometricPinResetResult.NotAuthorised
            PinRules.validate(newPin)?.let { return@withLock BiometricPinResetResult.InvalidNewPin(it) }
            try {
                val record = pinVerifier.create(newPin, iterationsProvider())
                store.write(StoreFile.PinVerifier, record.encode())
                saveThrottle(throttle.recordSuccess()) // a forgotten PIN usually means a lockout: clear it
                pinResetGrant = false
                BiometricPinResetResult.Success
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BiometricPinResetResult.Error
            }
        }
    }

    /** Deletes the biometric wrapped copy first (commit marker), then its Keystore key. Caller holds the mutex or is single-threaded. */
    private fun removeBiometric() {
        store.delete(StoreFile.BiometricWrappedKey)
        keys.delete(keys.aliases.biometricWrap)
    }

    // ------------------------------------------------------------------ erase and reset

    override suspend fun eraseAndReset(): ResetResult = withContext(dispatcher) {
        mutex.withLock {
            lockGeneration.incrementAndGet()
            holder.clear()
            pinResetGrant = false
            lockState.lock()
            try {
                eraseData() // the database first: if this fails nothing else is touched
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock ResetResult.Failed
            }
            try {
                wipeSecurityRecordsAndKeys()
                _state.value = SecurityState.Uninitialized
                ResetResult.Success
            } catch (e: Exception) {
                _state.value = detectState()
                ResetResult.Failed
            }
        }
    }

    // ------------------------------------------------------------------ internals

    private sealed interface PinCheck {
        data object Accepted : PinCheck
        class Rejected(val result: UnlockResult) : PinCheck
        class Recovery(val reason: RecoveryReason) : PinCheck
    }

    /** Throttle check, count-before-verify, then PIN verification. Caller holds the mutex. */
    private fun checkPin(pin: CharArray): PinCheck {
        val stored = loadThrottle()
        val evaluation = throttle.evaluate(stored)
        (evaluation.decision as? ThrottleDecision.LockedOut)?.let {
            if (evaluation.state != stored) saveThrottle(evaluation.state)
            return PinCheck.Rejected(UnlockResult.LockedOut(it.remainingMs)) // the PIN is not even looked at
        }
        val provisional = throttle.recordFailure(evaluation.state)
        saveThrottle(provisional) // persisted BEFORE verification

        val record = try {
            PinVerifierRecord.decode(store.read(StoreFile.PinVerifier) ?: return PinCheck.Recovery(RecoveryReason.DataCorrupt))
        } catch (_: BlobFormatException) {
            return PinCheck.Recovery(RecoveryReason.DataCorrupt)
        }
        val correct = try {
            pinVerifier.verify(pin, record)
        } catch (_: KeystoreException) {
            return PinCheck.Recovery(RecoveryReason.KeysLost)
        }
        if (correct) return PinCheck.Accepted
        return PinCheck.Rejected(
            if (provisional.lockoutDurationMs > 0) {
                UnlockResult.LockedOut(provisional.lockoutDurationMs)
            } else {
                UnlockResult.Incorrect(AttemptThrottle.attemptsBeforeLockout(provisional.failedAttempts))
            },
        )
    }

    private var lastRecoveryReason = RecoveryReason.DataCorrupt
    private fun currentRecoveryReason() = lastRecoveryReason

    private fun recovery(reason: RecoveryReason) {
        lastRecoveryReason = reason
        holder.clear()
        pinResetGrant = false
        _state.value = SecurityState.RecoveryRequired(reason)
        lockState.lock()
    }

    /** Unwraps the database key with the PIN-path key. On any failure the state becomes RecoveryRequired and null is returned. */
    private fun unwrapDatabaseKey(): ByteArray? = try {
        val blob = WrappedKeyBlob.decode(store.read(StoreFile.PinWrappedKey) ?: throw BlobFormatException("missing"))
        wrapper.unwrap(keys.pinWrapKey(), blob, WrapPurpose.Pin)
    } catch (_: BlobFormatException) {
        recovery(RecoveryReason.DataCorrupt); null
    } catch (_: KeystoreException) {
        recovery(RecoveryReason.KeysLost); null
    }

    private fun detectState(): SecurityState = try {
        val blob = store.read(StoreFile.PinWrappedKey)
        val verifier = store.read(StoreFile.PinVerifier)
        when {
            // No committed key. Debris from an aborted setup is fine, but an existing database means its key is gone.
            blob == null -> if (existingData()) recoveryState(RecoveryReason.KeysLost) else SecurityState.Uninitialized
            verifier == null -> recoveryState(RecoveryReason.DataCorrupt)
            else -> {
                WrappedKeyBlob.decode(blob)
                PinVerifierRecord.decode(verifier)
                if (keys.contains(keys.aliases.pinWrap) && keys.contains(keys.aliases.pepper)) {
                    SecurityState.Locked
                } else {
                    recoveryState(RecoveryReason.KeysLost)
                }
            }
        }
    } catch (_: BlobFormatException) {
        recoveryState(RecoveryReason.DataCorrupt)
    } catch (_: IOException) {
        recoveryState(RecoveryReason.DataCorrupt)
    }

    private fun recoveryState(reason: RecoveryReason): SecurityState {
        lastRecoveryReason = reason
        return SecurityState.RecoveryRequired(reason)
    }

    private fun loadThrottle(): ThrottleState {
        val bytes = store.read(StoreFile.Throttle) ?: return ThrottleState()
        return try {
            ThrottleStateCodec.decode(bytes)
        } catch (_: BlobFormatException) {
            // Corrupt counter: fail safe by assuming the first lockout threshold was just reached.
            var s = ThrottleState()
            repeat(5) { s = throttle.recordFailure(s) }
            s
        }
    }

    private fun saveThrottle(state: ThrottleState) = store.write(StoreFile.Throttle, ThrottleStateCodec.encode(state))

    private fun wipeSecurityRecordsAndKeys() {
        // The wrapped-key file (commit marker) goes first.
        listOf(StoreFile.PinWrappedKey, StoreFile.BiometricWrappedKey, StoreFile.PinVerifier, StoreFile.Throttle).forEach(store::delete)
        keys.deleteAll()
    }
}
