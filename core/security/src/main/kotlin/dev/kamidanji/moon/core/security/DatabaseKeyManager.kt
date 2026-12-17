package dev.kamidanji.moon.core.security

import dev.kamidanji.moon.core.common.DatabaseKeyProvider
import dev.kamidanji.moon.core.security.pure.PinPolicy
import kotlinx.coroutines.flow.StateFlow

/** Why a PIN was rejected during setup or change. */
enum class PinProblem { TooShort, TooLong, NonDigit, AllIdentical, Sequential }

/** PIN rules, exposed so UI can validate while the user types. 6-12 digits, no repeated digit, no straight run. */
object PinRules {
    const val MIN_LENGTH = PinPolicy.MIN_LENGTH
    const val MAX_LENGTH = PinPolicy.MAX_LENGTH

    /** Returns the first rule the PIN breaks, or null if it is acceptable. */
    fun validate(pin: CharArray): PinProblem? = when ((PinPolicy.validate(pin) as? PinPolicy.Result.Invalid)?.violation) {
        null -> null
        PinPolicy.Violation.TooShort -> PinProblem.TooShort
        PinPolicy.Violation.TooLong -> PinProblem.TooLong
        PinPolicy.Violation.NonDigit -> PinProblem.NonDigit
        PinPolicy.Violation.AllIdentical -> PinProblem.AllIdentical
        PinPolicy.Violation.Sequential -> PinProblem.Sequential
    }
}

sealed interface ProvisionResult {
    /** Set up complete; the app is now [SecurityState.Unlocked]. */
    data object Success : ProvisionResult
    data class InvalidPin(val problem: PinProblem) : ProvisionResult

    /** Setup is only possible from [SecurityState.Uninitialized]. */
    data object NotAvailable : ProvisionResult

    /** Storage or Keystore failure. Nothing was left behind. */
    data object Failed : ProvisionResult
}

sealed interface UnlockResult {
    data object Success : UnlockResult

    /** Wrong PIN. [attemptsBeforeLockout] more wrong attempts are allowed before a lockout starts. */
    data class Incorrect(val attemptsBeforeLockout: Int) : UnlockResult

    /** Too many wrong attempts. The PIN was not checked. */
    data class LockedOut(val retryAfterMillis: Long) : UnlockResult
    data object NotProvisioned : UnlockResult
    data class RecoveryRequired(val reason: RecoveryReason) : UnlockResult

    /** Storage failure, or the operation was interrupted by [DatabaseKeyManager.lock]. Safe to retry. */
    data object Error : UnlockResult
}

sealed interface PinChangeResult {
    data object Success : PinChangeResult
    data class InvalidNewPin(val problem: PinProblem) : PinChangeResult
    data class CurrentPinIncorrect(val attemptsBeforeLockout: Int) : PinChangeResult
    data class LockedOut(val retryAfterMillis: Long) : PinChangeResult

    /** Changing the PIN requires the app to be unlocked. */
    data object NotUnlocked : PinChangeResult
    data class RecoveryRequired(val reason: RecoveryReason) : PinChangeResult
    data object Error : PinChangeResult
}

/** Biometric unlock status. */
sealed interface BiometricStatus {
    data object Enabled : BiometricStatus

    /** Not enabled; [availability] says whether the device could enable it now. */
    data class NotEnabled(val availability: BiometricAvailability) : BiometricStatus
}

sealed interface BiometricEnableResult {
    data object Success : BiometricEnableResult
    data object NotUnlocked : BiometricEnableResult
    data class Unavailable(val availability: BiometricAvailability) : BiometricEnableResult
    data object Cancelled : BiometricEnableResult
    data object SystemLockout : BiometricEnableResult

    /** Authentication or storage failed. Nothing was left behind. */
    data object Failed : BiometricEnableResult
}

sealed interface BiometricUnlockResult {
    data object Success : BiometricUnlockResult
    data object NotEnabled : BiometricUnlockResult

    /** Not in [SecurityState.Locked]. */
    data object NotLocked : BiometricUnlockResult
    data object Cancelled : BiometricUnlockResult
    data object SystemLockout : BiometricUnlockResult

    /** Biometrics were added or removed in system settings: the biometric key is gone. Use the PIN, then re-enable. */
    data object BiometricsChanged : BiometricUnlockResult
    data class RecoveryRequired(val reason: RecoveryReason) : BiometricUnlockResult
    data object Error : BiometricUnlockResult
}

sealed interface BiometricPinResetResult {
    data object Success : BiometricPinResetResult

    /** The current session was not unlocked by biometric, or the one-time permission was already used. */
    data object NotAuthorised : BiometricPinResetResult
    data class InvalidNewPin(val problem: PinProblem) : BiometricPinResetResult
    data object Error : BiometricPinResetResult
}

sealed interface ResetResult {
    data object Success : ResetResult

    /** Deleting the database failed, so keys and records were left untouched. State is unchanged. */
    data object Failed : ResetResult
}

/**
 * Owns the random database key and its protection. See docs/SECURITY.md.
 *
 * - The key is random, never derived from the PIN, and stored only as Keystore-wrapped blobs.
 * - [unlockWithPin] checks the PIN (throttled) and only then unwraps the key into memory.
 * - [lock] wipes the in-memory key. [getDatabaseKey] throws [dev.kamidanji.moon.core.common.DatabaseLockedException]
 *   whenever the key is not in memory.
 * - Nothing is ever regenerated silently. Lost or corrupt key material leads to
 *   [SecurityState.RecoveryRequired] and requires [eraseAndReset].
 *
 * PIN arrays passed in are never retained or modified; callers should wipe them afterwards.
 */
interface DatabaseKeyManager : DatabaseKeyProvider {
    val state: StateFlow<SecurityState>

    /** First-run setup: generates the database key and protects it. */
    suspend fun provision(pin: CharArray): ProvisionResult

    suspend fun unlockWithPin(pin: CharArray): UnlockResult

    /** Changes the PIN only. A fresh salt and verifier are created. The database key and its wrapped blob are untouched. */
    suspend fun changePin(currentPin: CharArray, newPin: CharArray): PinChangeResult

    // ---- Biometric path. Independent of the PIN path: a biometric failure never affects the PIN, and vice versa.

    /** Whether biometric unlock is enabled, or if not, whether it could be. Read from disk and the Keystore. */
    suspend fun biometricStatus(): BiometricStatus

    /**
     * Opt in to biometric unlock. Requires [SecurityState.Unlocked]. Creates a separate biometric-bound Keystore
     * key and wraps the same database key with it, after one successful biometric authentication via [authorizer].
     * Nothing is stored if authentication does not succeed.
     */
    suspend fun enableBiometric(authorizer: BiometricAuthorizer): BiometricEnableResult

    /** Removes the biometric key and its wrapped copy. The PIN path is unaffected. Safe in any state. */
    suspend fun disableBiometric()

    /**
     * Unlocks with a biometric. Does not touch, count towards or depend on the PIN throttle (Android applies
     * its own biometric lockout). If Android reports that the biometric set changed, biometric unlock is
     * switched off ([BiometricUnlockResult.BiometricsChanged]) and the PIN still works.
     */
    suspend fun unlockWithBiometric(authorizer: BiometricAuthorizer): BiometricUnlockResult

    /**
     * Forgotten-PIN recovery: valid only in the session that was just unlocked by [unlockWithBiometric], and only
     * once. Sets a new PIN without asking for the old one and clears the PIN throttle. Device credentials are
     * deliberately never accepted here.
     */
    suspend fun resetPinAfterBiometricUnlock(newPin: CharArray): BiometricPinResetResult

    /** Wipes the in-memory key immediately. Safe to call from any thread and in any state. */
    fun lock()

    /**
     * Irreversibly destroys all stored data and security keys, then returns to [SecurityState.Uninitialized].
     * Works in every state, including [SecurityState.RecoveryRequired]. It deliberately needs no PIN: someone
     * holding the phone can wipe the data but cannot read it. The UI must warn the user clearly and require confirmation.
     */
    suspend fun eraseAndReset(): ResetResult
}
