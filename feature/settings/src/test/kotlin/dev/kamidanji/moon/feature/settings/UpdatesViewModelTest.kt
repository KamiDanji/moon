package dev.kamidanji.moon.feature.settings

import dev.kamidanji.moon.core.common.AppUpdates
import dev.kamidanji.moon.core.common.AvailableUpdate
import dev.kamidanji.moon.core.common.InstallRequest
import dev.kamidanji.moon.core.common.UpdateError
import dev.kamidanji.moon.core.common.UpdateState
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UpdatesViewModelTest {
    private val update = AvailableUpdate("1.1.0", "Fixes", 5000)

    private class FakeUpdates : AppUpdates {
        override val currentVersion = "1.0.0"
        val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
        override val state: StateFlow<UpdateState> = _state
        var checks = 0
        var downloads = 0
        var installs = 0
        var gate: CompletableDeferred<Unit>? = null
        var downloadCancelled = false
        var installResult = InstallRequest.Started
        override suspend fun check() { checks++; gate?.await() }
        override suspend fun download() {
            downloads++
            try { gate?.await() } catch (e: kotlinx.coroutines.CancellationException) { downloadCancelled = true; throw e }
        }
        override suspend fun install(): InstallRequest { installs++; return installResult }
    }

    private val dispatcher = StandardTestDispatcher()
    private val fake = FakeUpdates()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm() = UpdatesViewModel(fake)

    @Test fun mirrorsTheVersionAndStateOfTheUpdateSource() = runTest(dispatcher) {
        fake._state.value = UpdateState.UpToDate
        val vm = vm()
        advanceUntilIdle()
        assertEquals("1.0.0", vm.uiState.value.currentVersion)
        assertEquals(UpdateState.UpToDate, vm.uiState.value.update)
        fake._state.value = UpdateState.Available(update)
        advanceUntilIdle()
        assertEquals(UpdateState.Available(update), vm.uiState.value.update)
    }

    @Test fun nothingRunsOnItsOwn() = runTest(dispatcher) {
        vm(); advanceUntilIdle()
        assertEquals(0, fake.checks + fake.downloads + fake.installs)
    }

    @Test fun eachButtonCallsItsStep() = runTest(dispatcher) {
        val vm = vm()
        vm.check(); advanceUntilIdle()
        vm.download(); advanceUntilIdle()
        vm.install(); advanceUntilIdle()
        assertEquals(listOf(1, 1, 1), listOf(fake.checks, fake.downloads, fake.installs))
    }

    @Test fun aSecondTapIsIgnoredWhileAStepRuns() = runTest(dispatcher) {
        fake.gate = CompletableDeferred()
        val vm = vm()
        vm.check(); advanceUntilIdle()
        vm.check(); vm.download(); vm.install(); advanceUntilIdle()
        assertEquals(listOf(1, 0, 0), listOf(fake.checks, fake.downloads, fake.installs))
        fake.gate!!.complete(Unit); advanceUntilIdle()
        vm.download(); advanceUntilIdle()
        assertEquals(1, fake.downloads)
    }

    @Test fun cancelStopsARunningDownload() = runTest(dispatcher) {
        fake.gate = CompletableDeferred()
        val vm = vm()
        vm.download(); advanceUntilIdle()
        vm.cancel(); advanceUntilIdle()
        assertTrue(fake.downloadCancelled)
        vm.download(); advanceUntilIdle()
        assertEquals("a new step may start after cancelling", 2, fake.downloads)
    }

    @Test fun missingInstallPermissionIsShownUntilTheUserActsOrTheStateMovesOn() = runTest(dispatcher) {
        fake._state.value = UpdateState.Ready(update)
        fake.installResult = InstallRequest.NeedsInstallPermission
        val vm = vm(); advanceUntilIdle()
        vm.install(); advanceUntilIdle()
        assertTrue(vm.uiState.value.needsInstallPermission)
        vm.permissionPromptShown()
        assertFalse(vm.uiState.value.needsInstallPermission)
        vm.install(); advanceUntilIdle()
        assertTrue(vm.uiState.value.needsInstallPermission)
        fake._state.value = UpdateState.WaitingForInstaller(update); advanceUntilIdle()
        assertFalse("prompt must go away once the install is under way", vm.uiState.value.needsInstallPermission)
    }

    @Test fun aSuccessfulHandOffShowsNoPermissionPrompt() = runTest(dispatcher) {
        fake._state.value = UpdateState.Ready(update)
        val vm = vm(); advanceUntilIdle()
        vm.install(); advanceUntilIdle()
        assertFalse(vm.uiState.value.needsInstallPermission)
    }

    @Test fun failuresAreSurfacedThroughTheState() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        fake._state.value = UpdateState.Failed(UpdateError.Network, update); advanceUntilIdle()
        assertEquals(UpdateState.Failed(UpdateError.Network, update), vm.uiState.value.update)
    }
}
