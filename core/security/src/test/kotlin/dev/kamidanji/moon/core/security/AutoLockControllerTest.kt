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
}
