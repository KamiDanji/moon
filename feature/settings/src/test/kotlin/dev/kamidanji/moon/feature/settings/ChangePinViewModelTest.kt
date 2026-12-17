package dev.kamidanji.moon.feature.settings

import dev.kamidanji.moon.core.common.AutoLockOption
import dev.kamidanji.moon.core.common.ChangePinResult
import dev.kamidanji.moon.core.common.EnableBiometricResult
import dev.kamidanji.moon.core.common.NewPinProblem
import dev.kamidanji.moon.core.common.SecuritySettings
import dev.kamidanji.moon.core.common.SecuritySettingsState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChangePinViewModelTest {
    private class Call(val current: String, val new: String, val currentArray: CharArray, val newArray: CharArray)

    private class FakeSettings : SecuritySettings {
        override val state: StateFlow<SecuritySettingsState> = MutableStateFlow(SecuritySettingsState())
        val calls = mutableListOf<Call>()
        var results = ArrayDeque<ChangePinResult>()
        var gate: CompletableDeferred<Unit>? = null
        var duringCall: (() -> Unit)? = null
        override suspend fun refresh() = Unit
        override suspend fun enableBiometric(): EnableBiometricResult = error("unused")
        override suspend fun disableBiometric() = error("unused")
        override suspend fun setAutoLock(option: AutoLockOption): Boolean = error("unused")
        override suspend fun changePin(currentPin: CharArray, newPin: CharArray): ChangePinResult {
            calls += Call(String(currentPin), String(newPin), currentPin, newPin)
            duringCall?.invoke()
            gate?.await()
            return results.removeFirstOrNull() ?: ChangePinResult.Success
        }
    }

    private val dispatcher = StandardTestDispatcher()
    private val fake = FakeSettings()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm() = ChangePinViewModel(fake)
    private fun ChangePinViewModel.type(pin: String) = pin.forEach(::onDigit)
    private val ChangePinViewModel.s get() = uiState.value

    private fun ChangePinViewModel.enterCurrentAndNew(current: String = "246810", new: String = "135792") {
        type(current); onSubmit()
        type(new); onSubmit()
    }

    @Test fun startsClosedAndOpensAtTheCurrentPinStep() = runTest(dispatcher) {
        val vm = vm()
        assertFalse(vm.s.active)
        vm.start()
        assertTrue(vm.s.active); assertEquals(ChangePinStep.Current, vm.s.step); assertEquals(0, vm.s.pinLength)
    }

    @Test fun digitsAreCountedAndOnlyDigitsAreAcceptedUpToTheMaximum() = runTest(dispatcher) {
        val vm = vm(); vm.start()
        vm.onDigit('a'); vm.onDigit(' '); vm.onDigit('\u0000')
        assertEquals(0, vm.s.pinLength)
        vm.type("12345678901234")
        assertEquals(12, vm.s.pinLength)
        vm.onBackspace(); assertEquals(11, vm.s.pinLength)
    }

    @Test fun nothingIsAcceptedWhileClosed() = runTest(dispatcher) {
        val vm = vm()
        vm.type("123456"); vm.onSubmit()
        assertEquals(0, vm.s.pinLength); assertTrue(fake.calls.isEmpty())
    }

    @Test fun continueNeedsAtLeastSixDigits() = runTest(dispatcher) {
        val vm = vm(); vm.start()
        vm.type("24681"); assertFalse(vm.s.canSubmit)
        vm.onSubmit(); assertEquals(ChangePinStep.Current, vm.s.step)
        vm.onDigit('0'); assertTrue(vm.s.canSubmit)
    }

    @Test fun theFullFlowChangesThePinOnceAndClosesWithASuccessFlag() = runTest(dispatcher) {
        val vm = vm(); vm.start()
        vm.type("246810"); vm.onSubmit()
        assertEquals(ChangePinStep.New, vm.s.step); assertEquals(0, vm.s.pinLength)
        vm.type("135792"); vm.onSubmit()
        assertEquals(ChangePinStep.Confirm, vm.s.step)
        vm.type("135792"); vm.onSubmit()
        advanceUntilIdle()
        assertEquals(1, fake.calls.size)
        assertEquals("246810", fake.calls[0].current); assertEquals("135792", fake.calls[0].new)
        assertFalse(vm.s.active); assertTrue(vm.s.changed); assertFalse(vm.s.busy); assertNull(vm.s.message)
    }

    @Test fun aMismatchedConfirmationNeverReachesTheSettingsAndAsksForTheNewPinAgain() = runTest(dispatcher) {
        val vm = vm(); vm.start(); vm.enterCurrentAndNew()
        vm.type("135793"); vm.onSubmit(); advanceUntilIdle()
        assertTrue(fake.calls.isEmpty())
        assertEquals(ChangePinStep.New, vm.s.step); assertEquals(ChangePinMessage.Mismatch, vm.s.message)
        // The current PIN is kept, so a correct pair now goes through with the original current PIN.
        vm.type("864209"); vm.onSubmit(); vm.type("864209"); vm.onSubmit(); advanceUntilIdle()
        assertEquals("246810", fake.calls.single().current); assertEquals("864209", fake.calls.single().new)
        assertTrue(vm.s.changed)
    }

    @Test fun aWrongCurrentPinReturnsToTheFirstStepWithTheAttemptsLeft() = runTest(dispatcher) {
        fake.results += ChangePinResult.WrongCurrentPin(3)
        val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
        assertTrue(vm.s.active); assertFalse(vm.s.changed)
        assertEquals(ChangePinStep.Current, vm.s.step); assertEquals(0, vm.s.pinLength)
        assertEquals(ChangePinMessage.WrongCurrent(3), vm.s.message)
    }

    @Test fun theNewPinIsRefusedWithItsReasonAndTheCurrentPinIsKept() = runTest(dispatcher) {
        for (problem in NewPinProblem.entries) {
            fake.calls.clear()
            fake.results += ChangePinResult.InvalidNewPin(problem)
            val vm = vm(); vm.start(); vm.enterCurrentAndNew(new = "111111"); vm.type("111111"); vm.onSubmit(); advanceUntilIdle()
            assertEquals(ChangePinStep.New, vm.s.step)
            assertEquals(ChangePinMessage.InvalidNew(problem), vm.s.message)
            vm.type("864209"); vm.onSubmit(); vm.type("864209"); vm.onSubmit(); advanceUntilIdle()
            assertEquals("246810", fake.calls.last().current)
            assertEquals("864209", fake.calls.last().new)
            assertTrue(vm.s.changed)
        }
    }

    @Test fun theSamePinIsExplainedAndAsksForADifferentNewPin() = runTest(dispatcher) {
        fake.results += ChangePinResult.SameAsCurrent
        val vm = vm(); vm.start(); vm.enterCurrentAndNew("246810", "246810"); vm.type("246810"); vm.onSubmit(); advanceUntilIdle()
        assertEquals(ChangePinStep.New, vm.s.step); assertEquals(ChangePinMessage.SameAsCurrent, vm.s.message)
    }

    @Test fun lockoutCountsDownBlocksTheKeypadAndThenReleasesIt() = runTest(dispatcher) {
        fake.results += ChangePinResult.LockedOut(3_000)
        val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
        // advanceUntilIdle also ran the whole countdown; start again to watch it.
        assertEquals(0, vm.s.lockoutSeconds)
        fake.results += ChangePinResult.LockedOut(3_000)
        vm.type("246810"); vm.onSubmit(); vm.type("135792"); vm.onSubmit(); vm.type("135792"); vm.onSubmit()
        advanceTimeBy(1); 
        assertEquals(3, vm.s.lockoutSeconds); assertEquals(ChangePinMessage.LockedOut, vm.s.message)
        vm.onDigit('1'); assertEquals("digits are ignored while locked out", 0, vm.s.pinLength)
        assertFalse(vm.s.canSubmit)
        advanceTimeBy(1_000); assertEquals(2, vm.s.lockoutSeconds)
        advanceUntilIdle()
        assertEquals(0, vm.s.lockoutSeconds); assertNull(vm.s.message)
        vm.onDigit('1'); assertEquals(1, vm.s.pinLength)
    }

    @Test fun recoveryRequiredAndFailureShowTheirOwnMessagesAndChangeNothing() = runTest(dispatcher) {
        for ((result, message) in listOf(
            ChangePinResult.RecoveryRequired to ChangePinMessage.RecoveryRequired,
            ChangePinResult.Failed to ChangePinMessage.Failed,
        )) {
            fake.results += result
            val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
            assertEquals(message, vm.s.message); assertFalse(vm.s.changed); assertEquals(ChangePinStep.Current, vm.s.step)
        }
    }

    @Test fun backWalksOneStepAtATimeAndClosesFromTheFirst() = runTest(dispatcher) {
        val vm = vm(); vm.start(); vm.type("246810"); vm.onSubmit(); vm.type("135792"); vm.onSubmit()
        assertEquals(ChangePinStep.Confirm, vm.s.step)
        vm.onBack(); assertEquals(ChangePinStep.New, vm.s.step); assertEquals(0, vm.s.pinLength)
        vm.onBack(); assertEquals(ChangePinStep.Current, vm.s.step)
        vm.onBack(); assertFalse(vm.s.active)
    }

    @Test fun goingBackToTheFirstStepForgetsTheCurrentPin() = runTest(dispatcher) {
        val vm = vm(); vm.start(); vm.type("246810"); vm.onSubmit()
        vm.onBack() // New -> Current
        vm.type("999888"); vm.onSubmit(); vm.type("135792"); vm.onSubmit(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
        assertEquals("999888", fake.calls.single().current)
    }

    @Test fun cancelWipesEverythingSoAFreshStartSeesNothingOld() = runTest(dispatcher) {
        val vm = vm(); vm.start(); vm.type("246810"); vm.onSubmit(); vm.type("135792"); vm.onSubmit(); vm.type("13")
        vm.cancel()
        assertFalse(vm.s.active); assertEquals(0, vm.s.pinLength)
        vm.start()
        vm.type("111222"); vm.onSubmit(); vm.type("333444"); vm.onSubmit(); vm.type("333444"); vm.onSubmit(); advanceUntilIdle()
        assertEquals("111222", fake.calls.single().current); assertEquals("333444", fake.calls.single().new)
    }

    @Test fun everyPinArrayIsZeroedOnceTheCallHasReturned() = runTest(dispatcher) {
        val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
        val call = fake.calls.single()
        assertTrue(call.currentArray.all { it == '\u0000' }); assertTrue(call.newArray.all { it == '\u0000' })
        assertTrue(vm.s.changed)
    }

    @Test fun arraysAreZeroedAfterEveryKindOfFailureToo() = runTest(dispatcher) {
        for (result in listOf(
            ChangePinResult.WrongCurrentPin(2), ChangePinResult.LockedOut(1_000), ChangePinResult.RecoveryRequired,
            ChangePinResult.Failed, ChangePinResult.InvalidNewPin(NewPinProblem.Sequential), ChangePinResult.SameAsCurrent,
        )) {
            fake.calls.clear(); fake.results += result
            val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
            val call = fake.calls.single()
            assertTrue("new array for $result", call.newArray.all { it == '\u0000' })
            val keepsCurrent = result is ChangePinResult.InvalidNewPin || result == ChangePinResult.SameAsCurrent
            if (!keepsCurrent) assertTrue("current array for $result", call.currentArray.all { it == '\u0000' })
            vm.cancel(); advanceUntilIdle()
            assertTrue("after cancel for $result", call.currentArray.all { it == '\u0000' })
        }
    }

    @Test fun leavingWhileTheChangeIsBeingWrittenDoesNotTouchThePinsUntilTheCallReturns() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>(); fake.gate = gate
        var current = ""; var new = ""
        val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
        assertTrue(vm.s.busy)
        vm.cancel(); advanceUntilIdle()
        val call = fake.calls.single()
        current = String(call.currentArray); new = String(call.newArray)
        assertEquals("the arrays must be intact while the call is in progress", "246810", current)
        assertEquals("135792", new)
        assertTrue("still showing progress until it returns", vm.s.active)
        gate.complete(Unit); advanceUntilIdle()
        assertFalse(vm.s.active); assertFalse(vm.s.busy)
        assertTrue(call.currentArray.all { it == '\u0000' }); assertTrue(call.newArray.all { it == '\u0000' })
    }

    @Test fun leavingDuringAFailingChangeStillClosesTheScreenAndWipesEverythingAfterwards() = runTest(dispatcher) {
        for (result in listOf(ChangePinResult.WrongCurrentPin(2), ChangePinResult.InvalidNewPin(NewPinProblem.TooShort), ChangePinResult.Failed)) {
            fake.calls.clear(); fake.results += result
            val gate = CompletableDeferred<Unit>(); fake.gate = gate
            val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
            vm.cancel(); advanceUntilIdle()
            gate.complete(Unit); advanceUntilIdle()
            val call = fake.calls.single()
            assertFalse("closed after $result", vm.s.active)
            assertTrue(call.currentArray.all { it == '\u0000' }); assertTrue(call.newArray.all { it == '\u0000' })
        }
    }

    @Test fun onlyOneChangeRunsAtATimeAndStartIsIgnoredWhileBusy() = runTest(dispatcher) {
        fake.gate = CompletableDeferred()
        val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
        vm.onSubmit(); vm.onDigit('1'); vm.onBackspace(); vm.onBack(); vm.start(); advanceUntilIdle()
        assertEquals(1, fake.calls.size); assertTrue(vm.s.busy); assertTrue(vm.s.active)
        assertEquals(ChangePinStep.Confirm, vm.s.step)
        fake.gate!!.complete(Unit); advanceUntilIdle()
        assertTrue(vm.s.changed)
    }

    @Test fun theSuccessNoticeCanBeDismissedAndIsClearedByStartingAgain() = runTest(dispatcher) {
        val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
        assertTrue(vm.s.changed)
        vm.dismissChanged(); assertFalse(vm.s.changed)
        fake.calls.clear()
        vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
        assertTrue(vm.s.changed)
        vm.start(); assertFalse(vm.s.changed)
    }

    @Test fun backspaceAndDigitsAreIgnoredWhileTheCallRuns() = runTest(dispatcher) {
        fake.gate = CompletableDeferred()
        val vm = vm(); vm.start(); vm.enterCurrentAndNew(); vm.type("135792"); vm.onSubmit(); advanceUntilIdle()
        vm.onDigit('5'); assertEquals(0, vm.s.pinLength)
        fake.gate!!.complete(Unit); advanceUntilIdle()
    }
}
