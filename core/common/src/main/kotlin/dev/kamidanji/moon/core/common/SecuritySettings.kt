package dev.kamidanji.moon.core.common

import kotlinx.coroutines.flow.StateFlow

/**
 * The security preferences the Settings screen may show and change.
 *
 * This is the only security surface feature modules see. It is implemented in `core:security`, so a feature never
 * touches keys, PINs or the database. Nothing here can read or change the PIN, and turning biometrics off can
 * never affect PIN access or the database encryption.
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
