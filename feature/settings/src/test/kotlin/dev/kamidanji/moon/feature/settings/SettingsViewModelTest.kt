package dev.kamidanji.moon.feature.settings

import dev.kamidanji.moon.core.common.AutoLockOption
import dev.kamidanji.moon.core.common.BiometricSupport
import dev.kamidanji.moon.core.common.ChangePinResult
import dev.kamidanji.moon.core.common.EnableBiometricResult
import dev.kamidanji.moon.core.common.SecuritySettings
import dev.kamidanji.moon.core.common.SecuritySettingsState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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
class SettingsViewModelTest {
    private class FakeSettings : SecuritySettings {
        val _state = MutableStateFlow(SecuritySettingsState())
        override val state: StateFlow<SecuritySettingsState> = _state
        var refreshes = 0
        var enableResult: EnableBiometricResult = EnableBiometricResult.Enabled
        var enableGate: CompletableDeferred<Unit>? = null
        var enableCalls = 0
        var saveWorks = true
        override suspend fun refresh() { refreshes++; _state.value = _state.value.copy(loaded = true) }
        override suspend fun enableBiometric(): EnableBiometricResult {
            enableCalls++
            enableGate?.await()
            if (enableResult == EnableBiometricResult.Enabled) _state.value = _state.value.copy(biometricEnabled = true)
            return enableResult
        }
        override suspend fun disableBiometric() { _state.value = _state.value.copy(biometricEnabled = false) }
        override suspend fun changePin(currentPin: CharArray, newPin: CharArray): ChangePinResult = error("not used by SettingsViewModel")
        override suspend fun setAutoLock(option: AutoLockOption): Boolean {
            if (saveWorks) _state.value = _state.value.copy(autoLock = option)
            return saveWorks
        }
    }

    private val dispatcher = StandardTestDispatcher()
    private val fake = FakeSettings()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm() = SettingsViewModel(fake)

    @Test fun refreshesOnCreationAndShowsTheLoadedState() = runTest(dispatcher) {
        val vm = vm()
        assertFalse(vm.uiState.value.loaded)
        advanceUntilIdle()
        assertEquals(1, fake.refreshes)
        assertTrue(vm.uiState.value.loaded)
    }

    @Test fun enablingBiometricsReflectsInTheState() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.enableBiometric(); advanceUntilIdle()
        assertTrue(vm.uiState.value.biometricEnabled)
        assertNull(vm.uiState.value.message)
    }

    @Test fun eachFailureProducesItsOwnMessageAndLeavesItOff() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        mapOf(
            EnableBiometricResult.Cancelled to SettingsMessage.BiometricCancelled,
            EnableBiometricResult.SystemLockout to SettingsMessage.BiometricLockedOut,
            EnableBiometricResult.Failed to SettingsMessage.BiometricFailed,
            EnableBiometricResult.Unavailable(BiometricSupport.NoneEnrolled) to SettingsMessage.BiometricUnavailable(BiometricSupport.NoneEnrolled),
        ).forEach { (result, message) ->
            fake.enableResult = result
            vm.enableBiometric(); advanceUntilIdle()
            assertEquals("$result", message, vm.uiState.value.message)
            assertFalse(vm.uiState.value.biometricEnabled)
            vm.dismissMessage(); advanceUntilIdle()
            assertNull(vm.uiState.value.message)
        }
    }

    @Test fun aSecondTapWhileTheFirstActionRunsIsIgnored() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        fake.enableGate = CompletableDeferred()
        vm.enableBiometric(); advanceUntilIdle()
        assertTrue(vm.uiState.value.busy)
        vm.enableBiometric(); vm.disableBiometric(); advanceUntilIdle()
        assertEquals(1, fake.enableCalls)
        fake.enableGate!!.complete(Unit); advanceUntilIdle()
        assertFalse(vm.uiState.value.busy)
        assertTrue(vm.uiState.value.biometricEnabled)
    }

    @Test fun disablingBiometricsTurnsThemOffAndClearsOldMessages() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.enableBiometric(); advanceUntilIdle()
        vm.disableBiometric(); advanceUntilIdle()
        assertFalse(vm.uiState.value.biometricEnabled)
        assertNull(vm.uiState.value.message)
    }

    @Test fun autoLockChangeShowsAndASaveFailureIsReported() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.setAutoLock(AutoLockOption.Immediately); advanceUntilIdle()
        assertEquals(AutoLockOption.Immediately, vm.uiState.value.autoLock)
        fake.saveWorks = false
        vm.setAutoLock(AutoLockOption.OneMinute); advanceUntilIdle()
        assertEquals(SettingsMessage.AutoLockNotSaved, vm.uiState.value.message)
        assertEquals("shows the value actually in effect", AutoLockOption.Immediately, vm.uiState.value.autoLock)
    }
}
