package dev.kamidanji.moon.core.security

import dev.kamidanji.moon.core.common.DatabaseLockedException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.testTimeSource
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoLockControllerTest {
    private class FakeManager : DatabaseKeyManager {
        var locks = 0
        override val state: StateFlow<SecurityState> = MutableStateFlow(SecurityState.Unlocked)
        override fun lock() { locks++ }
        override fun getDatabaseKey(): ByteArray = throw DatabaseLockedException()
        override suspend fun provision(pin: CharArray) = ProvisionResult.NotAvailable
        override suspend fun unlockWithPin(pin: CharArray) = UnlockResult.Error
        override suspend fun changePin(currentPin: CharArray, newPin: CharArray) = PinChangeResult.Error
        override suspend fun eraseAndReset() = ResetResult.Failed
        override suspend fun biometricStatus() = BiometricStatus.NotEnabled(BiometricAvailability.Unsupported)
        override suspend fun enableBiometric(authorizer: BiometricAuthorizer) = BiometricEnableResult.Failed
        override suspend fun disableBiometric() = Unit
        override suspend fun unlockWithBiometric(authorizer: BiometricAuthorizer) = BiometricUnlockResult.Error
        override suspend fun resetPinAfterBiometricUnlock(newPin: CharArray) = BiometricPinResetResult.Error
    }

    private val manager = FakeManager()
    private var timeout = AutoLockTimeout.OneMinute
    private var now = 1_000L
    private val scope = TestScope()
    private val controller = AutoLockController(manager, { timeout }, { now }, scope.backgroundScope)

    @Test fun immediateTimeoutLocksAsSoonAsTheAppIsBackgrounded() {
        timeout = AutoLockTimeout.Immediately
        controller.onBackgrounded()
        assertEquals(1, manager.locks)
    }

    @Test fun oneMinuteTimerLocksAfterExactlyAMinuteInTheBackground() = scope.testScheduler.let { sched ->
        controller.onBackgrounded()
        scope.advanceTimeBy(59_999); scope.runCurrent()
        assertEquals(0, manager.locks)
        scope.advanceTimeBy(1); scope.runCurrent()
        assertEquals(1, manager.locks)
    }

    @Test fun returningBeforeTheTimeoutKeepsTheAppUnlockedAndCancelsTheTimer() {
        controller.onBackgrounded()
        now += 30_000
        scope.advanceTimeBy(30_000); scope.runCurrent()
        controller.onForegrounded()
        assertEquals(0, manager.locks)
        scope.advanceTimeBy(120_000); scope.runCurrent() // cancelled timer must not fire later
        assertEquals(0, manager.locks)
    }

    @Test fun returningAfterTheTimeoutLocksEvenIfTheTimerNeverRan() {
        // Process was frozen / device in deep sleep: the timer did not fire, but the monotonic clock advanced.
        controller.onBackgrounded()
        now += 61_000
        controller.onForegrounded()
        assertEquals(1, manager.locks)
    }

    @Test fun returnAtExactlyTheTimeoutLocks() {
        controller.onBackgrounded()
        now += 60_000
        controller.onForegrounded()
        assertEquals(1, manager.locks)
    }

    @Test fun foregroundWithoutBackgroundDoesNothing() {
        controller.onForegrounded()
        assertEquals(0, manager.locks)
    }

    @Test fun repeatedBackgroundForegroundCyclesDoNotAccumulateLocks() {
        repeat(3) {
            controller.onBackgrounded()
            now += 10_000
            controller.onForegrounded()
        }
        scope.advanceTimeBy(200_000); scope.runCurrent()
        assertEquals(0, manager.locks)
    }

    @Test fun settingChangeIsReadAtEachTransition() {
        controller.onBackgrounded()
        timeout = AutoLockTimeout.Immediately
        now += 1
        controller.onForegrounded()
        assertEquals(1, manager.locks)
    }
    // ---------------------------------------------------------------- system file picker allowance

    @Test fun whileThePickerIsOpenImmediateAutoLockWaitsTwoMinutes() {
        timeout = AutoLockTimeout.Immediately
        controller.systemPickerOpened()
        controller.onBackgrounded()
        assertEquals("must not lock at once", 0, manager.locks)
        scope.advanceTimeBy(119_999); scope.runCurrent()
        assertEquals(0, manager.locks)
        scope.advanceTimeBy(1); scope.runCurrent()
        assertEquals("must lock when the allowance ends", 1, manager.locks)
    }

    @Test fun returningFromThePickerWithinTheAllowanceKeepsTheAppUnlocked() {
        timeout = AutoLockTimeout.Immediately
        controller.systemPickerOpened()
        controller.onBackgrounded()
        now += 100_000
        scope.advanceTimeBy(100_000); scope.runCurrent()
        controller.onForegrounded()
        controller.systemPickerClosed()
        assertEquals(0, manager.locks)
        scope.advanceTimeBy(300_000); scope.runCurrent()
        assertEquals("the cancelled timer must not fire later", 0, manager.locks)
    }

    @Test fun returningFromThePickerAfterTheAllowanceLocksEvenIfTheTimerNeverRan() {
        timeout = AutoLockTimeout.Immediately
        controller.systemPickerOpened()
        controller.onBackgrounded()
        now += 120_000
        controller.onForegrounded()
        assertEquals(1, manager.locks)
    }

    @Test fun theAllowanceNeverShortensALongerConfiguredTimeout() {
        timeout = AutoLockTimeout.OneMinute
        controller.systemPickerOpened()
        controller.onBackgrounded()
        now += 90_000
        controller.onForegrounded()
        assertEquals("a minute-long setting still gets the two-minute allowance, not less", 0, manager.locks)
    }

    @Test fun onceThePickerIsClosedTheNormalRuleAppliesAgain() {
        timeout = AutoLockTimeout.Immediately
        controller.systemPickerOpened()
        controller.systemPickerClosed()
        controller.onBackgrounded()
        assertEquals(1, manager.locks)
    }

    @Test fun theAllowanceExpiresOnItsOwnIfThePickerNeverReports() {
        timeout = AutoLockTimeout.Immediately
        controller.systemPickerOpened()
        now += AutoLockController.PICKER_GRACE_EXPIRY_MS
        controller.onBackgrounded()
        assertEquals("an old allowance must not apply", 1, manager.locks)
    }

    @Test fun anAllowanceJustBeforeExpiryStillApplies() {
        timeout = AutoLockTimeout.Immediately
        controller.systemPickerOpened()
        now += AutoLockController.PICKER_GRACE_EXPIRY_MS - 1
        controller.onBackgrounded()
        assertEquals(0, manager.locks)
    }

    @Test fun theAllowanceEndsWithTheFirstReturnSoLaterBackgroundingIsNormal() {
        timeout = AutoLockTimeout.Immediately
        controller.systemPickerOpened()
        controller.onBackgrounded()
        controller.onForegrounded()
        controller.systemPickerClosed()
        controller.onBackgrounded()
        assertEquals(1, manager.locks)
    }
}
