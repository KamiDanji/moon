package dev.kamidanji.moon.core.common

import kotlinx.coroutines.flow.StateFlow

/**
 * The security preferences the Settings screen may show and change.
 *
 * This is the only security surface feature modules see. It is implemented in `core:security`, so a feature never
 * touches keys or the database. The one PIN operation is [changePin], which succeeds only when the caller proves the
 * current PIN. Nothing here can lock, unlock, erase or reset, and turning biometrics off can never affect PIN access or
 * the database encryption.
 */
interface SecuritySettings {
    val state: StateFlow<SecuritySettingsState>

    /** Re-reads the real state (biometrics can be switched off by Android when the phone's biometrics change). */
    suspend fun refresh()

    /**
     * Turns biometric unlock on. Checks availability first, asks for one successful biometric authentication, and
     * afterwards confirms that biometric unlock really is enabled. Anything short of that leaves it off.
     */
    suspend fun enableBiometric(): EnableBiometricResult

    /** Turns biometric unlock off. The PIN keeps working exactly as before. */
    suspend fun disableBiometric()

    /**
     * Replaces the PIN. The current PIN must be correct (wrong guesses count towards the normal lockout), and the
     * new PIN must follow the PIN rules and differ from the current one. The database key, biometric unlock and the
     * lock state are not affected.
     *
     * The caller owns both arrays and must zero them after the call returns; this never keeps or logs them.
     */
    suspend fun changePin(currentPin: CharArray, newPin: CharArray): ChangePinResult

    /** Returns false if the choice could not be saved; [state] then shows the value actually in effect. */
    suspend fun setAutoLock(option: AutoLockOption): Boolean
}

/** How long Moon may stay in the background before it locks. */
enum class AutoLockOption { Immediately, OneMinute }

/** Whether a strong biometric could be used on this phone right now. */
enum class BiometricSupport { Available, NoneEnrolled, NoHardware, TemporarilyUnavailable, Unsupported }

data class SecuritySettingsState(
    /** False until the first [SecuritySettings.refresh] has finished; the other fields are placeholders until then. */
    val loaded: Boolean = false,
    val biometricEnabled: Boolean = false,
    val biometricSupport: BiometricSupport = BiometricSupport.Unsupported,
    val autoLock: AutoLockOption = AutoLockOption.OneMinute,
)

sealed interface EnableBiometricResult {
    data object Enabled : EnableBiometricResult

    /** Not offered: no biometric hardware, nothing enrolled, or temporarily unavailable. No prompt was shown. */
    data class Unavailable(val support: BiometricSupport) : EnableBiometricResult
    data object Cancelled : EnableBiometricResult

    /** Android has locked biometrics after too many failed attempts. */
    data object SystemLockout : EnableBiometricResult

    /** The prompt could not be shown, authentication failed, or biometric unlock could not be confirmed. It is left off. */
    data object Failed : EnableBiometricResult
}

/** Why a new PIN was refused. Mirrors the PIN rules (6-12 digits, no single repeated digit, no straight run). */
enum class NewPinProblem { TooShort, TooLong, NonDigit, AllIdentical, Sequential }

sealed interface ChangePinResult {
    /** The PIN was replaced. */
    data object Success : ChangePinResult

    /** The new PIN breaks a rule. Nothing was changed and no attempt was counted. */
    data class InvalidNewPin(val problem: NewPinProblem) : ChangePinResult

    /** The new PIN equals the current one. Nothing was changed and no attempt was counted. */
    data object SameAsCurrent : ChangePinResult

    /** The current PIN was wrong. Nothing was changed. */
    data class WrongCurrentPin(val attemptsBeforeLockout: Int) : ChangePinResult

    /** Too many wrong attempts: PIN entry is locked for a while. */
    data class LockedOut(val retryAfterMillis: Long) : ChangePinResult

    /** The security records are damaged or lost. The PIN cannot be changed here; the lock screen offers recovery. */
    data object RecoveryRequired : ChangePinResult

    /** The app is not unlocked, or the change could not be completed. Nothing was changed. */
    data object Failed : ChangePinResult
}

/** The PIN length limits, shared so the keypad screens and the PIN rules can never disagree. */
object PinLimits {
    const val MIN_LENGTH = 6
    const val MAX_LENGTH = 12
}
