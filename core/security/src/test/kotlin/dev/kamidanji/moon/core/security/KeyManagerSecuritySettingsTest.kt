package dev.kamidanji.moon.core.security

import dev.kamidanji.moon.core.common.AutoLockOption
import dev.kamidanji.moon.core.common.BiometricSupport
import dev.kamidanji.moon.core.common.ChangePinResult
import dev.kamidanji.moon.core.common.DatabaseLockedException
import dev.kamidanji.moon.core.common.EnableBiometricResult
import dev.kamidanji.moon.core.common.NewPinProblem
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
        var pinChangeResult: PinChangeResult = PinChangeResult.Success
        var lastCurrent: String? = null
        var lastNew: String? = null

        override val state: StateFlow<SecurityState> = MutableStateFlow(SecurityState.Unlocked)
        override fun getDatabaseKey(): ByteArray = throw DatabaseLockedException()
        override fun lock() { calls += "lock" }
        override suspend fun provision(pin: CharArray): ProvisionResult { calls += "provision"; return ProvisionResult.NotAvailable }
        override suspend fun unlockWithPin(pin: CharArray): UnlockResult { calls += "unlockWithPin"; return UnlockResult.Error }
        override suspend fun changePin(currentPin: CharArray, newPin: CharArray): PinChangeResult {
            calls += "changePin"; lastCurrent = String(currentPin); lastNew = String(newPin)
            return pinChangeResult
        }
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

    @Test fun changingThePinPassesBothPinsAndOnlyCallsChangePin() = runBlocking<Unit> {
        val result = settings.changePin("246810".toCharArray(), "135792".toCharArray())
        assertEquals(ChangePinResult.Success, result)
        assertEquals("246810", manager.lastCurrent); assertEquals("135792", manager.lastNew)
        assertEquals(listOf("changePin"), manager.calls)
    }

    @Test fun everyKeyManagerPinResultMapsToItsOwnResult() = runBlocking<Unit> {
        val cases = listOf(
            PinChangeResult.Success to ChangePinResult.Success,
            PinChangeResult.InvalidNewPin(PinProblem.TooShort) to ChangePinResult.InvalidNewPin(NewPinProblem.TooShort),
            PinChangeResult.InvalidNewPin(PinProblem.TooLong) to ChangePinResult.InvalidNewPin(NewPinProblem.TooLong),
            PinChangeResult.InvalidNewPin(PinProblem.NonDigit) to ChangePinResult.InvalidNewPin(NewPinProblem.NonDigit),
            PinChangeResult.InvalidNewPin(PinProblem.AllIdentical) to ChangePinResult.InvalidNewPin(NewPinProblem.AllIdentical),
            PinChangeResult.InvalidNewPin(PinProblem.Sequential) to ChangePinResult.InvalidNewPin(NewPinProblem.Sequential),
            PinChangeResult.CurrentPinIncorrect(3) to ChangePinResult.WrongCurrentPin(3),
            PinChangeResult.LockedOut(30_000) to ChangePinResult.LockedOut(30_000),
            PinChangeResult.RecoveryRequired(RecoveryReason.KeysLost) to ChangePinResult.RecoveryRequired,
            PinChangeResult.RecoveryRequired(RecoveryReason.DataCorrupt) to ChangePinResult.RecoveryRequired,
            PinChangeResult.NotUnlocked to ChangePinResult.Failed,
            PinChangeResult.Error to ChangePinResult.Failed,
        )
        for ((from, to) in cases) {
            manager.pinChangeResult = from
            assertEquals("for $from", to, settings.changePin("246810".toCharArray(), "135792".toCharArray()))
        }
    }

    @Test fun theSamePinIsRefusedWithoutAskingTheKeyManagerOrCountingAnAttempt() = runBlocking<Unit> {
        assertEquals(ChangePinResult.SameAsCurrent, settings.changePin("246810".toCharArray(), "246810".toCharArray()))
        assertTrue("nothing may reach the manager: ${manager.calls}", manager.calls.isEmpty())
    }

    @Test fun anInvalidNewPinThatEqualsTheCurrentOneIsReportedAsInvalidNotAsTheSame() = runBlocking<Unit> {
        manager.pinChangeResult = PinChangeResult.InvalidNewPin(PinProblem.AllIdentical)
        assertEquals(
            ChangePinResult.InvalidNewPin(NewPinProblem.AllIdentical),
            settings.changePin("111111".toCharArray(), "111111".toCharArray()),
        )
    }

    @Test fun changingThePinDoesNotTouchBiometricsOrAutoLock() = runBlocking<Unit> {
        settings.enableBiometric(); stored = AutoLockTimeout.Immediately; settings.refresh()
        manager.calls.clear()
        settings.changePin("246810".toCharArray(), "135792".toCharArray())
        assertTrue(settings.state.value.biometricEnabled)
        assertEquals(AutoLockOption.Immediately, settings.state.value.autoLock)
        assertEquals(listOf("changePin"), manager.calls)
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
