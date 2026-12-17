package dev.kamidanji.moon.core.security

import dev.kamidanji.moon.core.common.AutoLockOption
import dev.kamidanji.moon.core.common.BiometricSupport
import dev.kamidanji.moon.core.common.DatabaseLockedException
import dev.kamidanji.moon.core.common.EnableBiometricResult
import java.io.IOException
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyManagerSecuritySettingsTest {
    /** Records every call so tests can prove which operations a settings action touches. */
    private class RecordingManager : DatabaseKeyManager {
        val calls = mutableListOf<String>()
        var enabled = false
        var availability = BiometricAvailability.Available
        var enableResult: BiometricEnableResult = BiometricEnableResult.Success
        /** When true, a "successful" enable does not actually leave biometrics enabled (a broken manager). */
        var enableSucceedsButNothingStored = false

        override val state: StateFlow<SecurityState> = MutableStateFlow(SecurityState.Unlocked)
        override fun getDatabaseKey(): ByteArray = throw DatabaseLockedException()
        override fun lock() { calls += "lock" }
        override suspend fun provision(pin: CharArray): ProvisionResult { calls += "provision"; return ProvisionResult.NotAvailable }
        override suspend fun unlockWithPin(pin: CharArray): UnlockResult { calls += "unlockWithPin"; return UnlockResult.Error }
        override suspend fun changePin(currentPin: CharArray, newPin: CharArray): PinChangeResult { calls += "changePin"; return PinChangeResult.Error }
        override suspend fun eraseAndReset(): ResetResult { calls += "eraseAndReset"; return ResetResult.Failed }
        override suspend fun biometricStatus(): BiometricStatus =
            if (enabled) BiometricStatus.Enabled else BiometricStatus.NotEnabled(availability)
        override suspend fun enableBiometric(authorizer: BiometricAuthorizer): BiometricEnableResult {
            calls += "enableBiometric"
            if (enableResult == BiometricEnableResult.Success && !enableSucceedsButNothingStored) enabled = true
            return enableResult
        }
        override suspend fun disableBiometric() { calls += "disableBiometric"; enabled = false }
        override suspend fun unlockWithBiometric(authorizer: BiometricAuthorizer): BiometricUnlockResult { calls += "unlockWithBiometric"; return BiometricUnlockResult.Error }
        override suspend fun resetPinAfterBiometricUnlock(newPin: CharArray): BiometricPinResetResult { calls += "resetPin"; return BiometricPinResetResult.Error }
    }

    private val manager = RecordingManager()
    private var stored = AutoLockTimeout.OneMinute
    private var writeFails = false
    private var authorizer: BiometricAuthorizer? = BiometricAuthorizer { _: Cipher -> error("the fake manager never calls the prompt") }
    private val settings = KeyManagerSecuritySettings(
        manager = manager,
        readAutoLock = { stored },
        writeAutoLock = { if (writeFails) throw IOException("disk full") else stored = it },
        authorizer = { authorizer },
        io = Dispatchers.Unconfined,
    )

    @Test fun stateIsNotLoadedUntilRefreshedThenReflectsTheRealValues() = runBlocking<Unit> {
        assertFalse(settings.state.value.loaded)
        stored = AutoLockTimeout.Immediately
        manager.availability = BiometricAvailability.NoneEnrolled
        settings.refresh()
        val s = settings.state.value
        assertTrue(s.loaded); assertFalse(s.biometricEnabled)
        assertEquals(BiometricSupport.NoneEnrolled, s.biometricSupport)
        assertEquals(AutoLockOption.Immediately, s.autoLock)
    }

    @Test fun enablingBiometricsWorksAndIsConfirmed() = runBlocking<Unit> {
        assertEquals(EnableBiometricResult.Enabled, settings.enableBiometric())
        assertTrue(settings.state.value.biometricEnabled)
        assertEquals(listOf("enableBiometric"), manager.calls)
    }

    @Test fun enablingWhenUnavailableNeverShowsAPromptAndLeavesItOff() = runBlocking<Unit> {
        for ((avail, support) in listOf(
            BiometricAvailability.NoneEnrolled to BiometricSupport.NoneEnrolled,
            BiometricAvailability.NoHardware to BiometricSupport.NoHardware,
            BiometricAvailability.TemporarilyUnavailable to BiometricSupport.TemporarilyUnavailable,
            BiometricAvailability.Unsupported to BiometricSupport.Unsupported,
        )) {
            manager.availability = avail
            assertEquals(EnableBiometricResult.Unavailable(support), settings.enableBiometric())
            assertFalse(settings.state.value.biometricEnabled)
        }
        assertTrue("no prompt-backed enable call may happen", manager.calls.isEmpty())
    }

    @Test fun enablingWithoutAScreenToShowThePromptOnFailsAndTouchesNothing() = runBlocking<Unit> {
        authorizer = null
        assertEquals(EnableBiometricResult.Failed, settings.enableBiometric())
        assertTrue(manager.calls.isEmpty())
        assertFalse(settings.state.value.biometricEnabled)
    }

    @Test fun cancelLockoutAndFailureAreReportedAndLeaveItOff() = runBlocking<Unit> {
        mapOf(
            BiometricEnableResult.Cancelled to EnableBiometricResult.Cancelled,
            BiometricEnableResult.SystemLockout to EnableBiometricResult.SystemLockout,
            BiometricEnableResult.Failed to EnableBiometricResult.Failed,
            BiometricEnableResult.NotUnlocked to EnableBiometricResult.Failed,
        ).forEach { (fromManager, expected) ->
            manager.enableResult = fromManager
            assertEquals("$fromManager", expected, settings.enableBiometric())
            assertFalse(settings.state.value.biometricEnabled)
        }
    }

    @Test fun aSuccessCodeWithoutARealConfigurationIsNotTrustedAndIsCleanedUp() = runBlocking<Unit> {
        manager.enableSucceedsButNothingStored = true
        assertEquals(EnableBiometricResult.Failed, settings.enableBiometric())
        assertFalse(settings.state.value.biometricEnabled)
        assertTrue(manager.calls.contains("disableBiometric"))
    }

    @Test fun enablingWhenAlreadyEnabledDoesNotPromptAgain() = runBlocking<Unit> {
        manager.enabled = true
        assertEquals(EnableBiometricResult.Enabled, settings.enableBiometric())
        assertTrue(manager.calls.isEmpty())
    }

    @Test fun disablingTurnsItOffAndTouchesNothingButTheBiometricKey() = runBlocking<Unit> {
        manager.enabled = true
        settings.refresh()
        assertTrue(settings.state.value.biometricEnabled)
        settings.disableBiometric()
        assertFalse(settings.state.value.biometricEnabled)
        assertEquals("only the biometric path may be touched", listOf("disableBiometric"), manager.calls)
    }

    @Test fun nothingInSettingsCanReachThePinOrLockOrEraseOperations() = runBlocking<Unit> {
        settings.refresh(); settings.enableBiometric(); settings.disableBiometric(); settings.setAutoLock(AutoLockOption.Immediately)
        val forbidden = setOf("provision", "unlockWithPin", "changePin", "eraseAndReset", "resetPin", "lock", "unlockWithBiometric")
        assertTrue("settings touched ${manager.calls}", manager.calls.none { it in forbidden })
    }

    @Test fun autoLockChoiceIsSavedAndReflected() = runBlocking<Unit> {
        assertTrue(settings.setAutoLock(AutoLockOption.Immediately))
        assertEquals(AutoLockTimeout.Immediately, stored)
        assertEquals(AutoLockOption.Immediately, settings.state.value.autoLock)
        assertTrue(settings.setAutoLock(AutoLockOption.OneMinute))
        assertEquals(AutoLockTimeout.OneMinute, stored)
        assertEquals(AutoLockOption.OneMinute, settings.state.value.autoLock)
    }

    @Test fun aFailedSaveReportsFalseAndShowsTheValueActuallyInEffect() = runBlocking<Unit> {
        writeFails = true
        assertFalse(settings.setAutoLock(AutoLockOption.Immediately))
        assertEquals(AutoLockOption.OneMinute, settings.state.value.autoLock)
    }

    @Test fun refreshPicksUpBiometricsBeingSwitchedOffBehindItsBack() = runBlocking<Unit> {
        manager.enabled = true
        settings.refresh()
        assertTrue(settings.state.value.biometricEnabled)
        manager.enabled = false // Android invalidated the key after a biometric change; the manager switched it off
        manager.availability = BiometricAvailability.Available
        settings.refresh()
        assertFalse(settings.state.value.biometricEnabled)
    }
}
