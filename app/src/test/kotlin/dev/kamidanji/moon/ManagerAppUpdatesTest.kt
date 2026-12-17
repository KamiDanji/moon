package dev.kamidanji.moon

import dev.kamidanji.moon.core.common.AvailableUpdate
import dev.kamidanji.moon.core.common.InstallRequest
import dev.kamidanji.moon.core.common.UpdateError
import dev.kamidanji.moon.core.common.UpdateState
import dev.kamidanji.moon.core.updater.ApkInstaller
import dev.kamidanji.moon.core.updater.AppVersion
import dev.kamidanji.moon.core.updater.CheckFailure
import dev.kamidanji.moon.core.updater.CheckOutcome
import dev.kamidanji.moon.core.updater.InstallStart
import dev.kamidanji.moon.core.updater.PackageFacts
import dev.kamidanji.moon.core.updater.PackageInspector
import dev.kamidanji.moon.core.updater.PrepareFailure
import dev.kamidanji.moon.core.updater.PrepareOutcome
import dev.kamidanji.moon.core.updater.ReleaseAsset
import dev.kamidanji.moon.core.updater.ReleaseInfo
import dev.kamidanji.moon.core.updater.StagedUpdate
import dev.kamidanji.moon.core.updater.UpdateService
import dev.kamidanji.moon.update.InstallEvent
import dev.kamidanji.moon.update.ManagerAppUpdates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ManagerAppUpdatesTest {
    private val release = ReleaseInfo(
        tag = "v1.1.0", version = AppVersion(1, 1, 0), notes = "Fixes",
        apk = ReleaseAsset("moon-1.1.0.apk", "https://x/apk", 5000), checksum = ReleaseAsset("moon-1.1.0.apk.sha256", "https://x/sum", 90),
    )
    private val available = AvailableUpdate("1.1.0", "Fixes", 5000)
    private val staged = StagedUpdate(File("moon-1.1.0.apk"), "ab".repeat(32), AppVersion(1, 1, 0))

    private class FakeService : UpdateService {
        var checkOutcome: CheckOutcome = CheckOutcome.UpToDate
        var prepareOutcome: PrepareOutcome = PrepareOutcome.Failed(PrepareFailure.Network)
        var progress = emptyList<Long>()
        var gate: CompletableDeferred<Unit>? = null
        var checkCalls = 0
        var prepareCalls = 0
        var discards = 0
        override suspend fun check(installedVersionName: String): CheckOutcome { checkCalls++; gate?.await(); return checkOutcome }
        override suspend fun prepare(release: ReleaseInfo, onProgress: (Long) -> Unit): PrepareOutcome {
            prepareCalls++; progress.forEach { onProgress(it); kotlinx.coroutines.yield() }; gate?.await(); return prepareOutcome
        }
        override fun discard() { discards++ }
    }

    private class FakeInstaller : ApkInstaller {
        var result: InstallStart = InstallStart.Started
        var calls = 0
        override suspend fun install(update: StagedUpdate): InstallStart { calls++; return result }
    }

    private val inspector = object : PackageInspector {
        override fun installed() = PackageFacts("dev.kamidanji.moon", "1.0.0", 1, setOf("aa".repeat(32)))
        override fun archive(file: File): PackageFacts? = null
    }

    private val service = FakeService()
    private val installer = FakeInstaller()
    private val events = MutableStateFlow<InstallEvent?>(null)

    private fun TestScope.updates() = ManagerAppUpdates(service, installer, inspector, events, backgroundScope)

    /** Brings the object to "downloaded and verified". */
    private suspend fun TestScope.ready(): ManagerAppUpdates {
        service.checkOutcome = CheckOutcome.Available(release)
        service.prepareOutcome = PrepareOutcome.Ready(staged)
        return updates().also { it.check(); it.download() }
    }

    @Test fun startsIdleAndReadsTheInstalledVersion() = runTest {
        val u = updates()
        assertEquals(UpdateState.Idle, u.state.value)
        assertEquals("1.0.0", u.currentVersion)
    }

    @Test fun checkReportsAnAvailableUpdateWithItsDetails() = runTest {
        service.checkOutcome = CheckOutcome.Available(release)
        val u = updates().also { it.check() }
        assertEquals(UpdateState.Available(available), u.state.value)
    }

    @Test fun checkReportsUpToDate() = runTest {
        val u = updates().also { it.check() }
        assertEquals(UpdateState.UpToDate, u.state.value)
    }

    @Test fun everyCheckFailureMapsToItsOwnError() = runTest {
        mapOf(
            CheckFailure.Network to UpdateError.Network,
            CheckFailure.RateLimited to UpdateError.RateLimited,
            CheckFailure.ServerError to UpdateError.ServerError,
            CheckFailure.InvalidRelease to UpdateError.InvalidRelease,
            CheckFailure.InstalledVersionUnreadable to UpdateError.InstalledVersionUnreadable,
            CheckFailure.Blocked to UpdateError.Blocked,
        ).forEach { (failure, error) ->
            service.checkOutcome = CheckOutcome.Failed(failure)
            val u = updates().also { it.check() }
            assertEquals(UpdateState.Failed(error), u.state.value)
        }
    }

    @Test fun aSecondCheckIsIgnoredWhileOneIsRunning() = runTest {
        service.gate = CompletableDeferred()
        val u = updates()
        val first = launch { u.check() }
        runCurrent()
        assertEquals(UpdateState.Checking, u.state.value)
        u.check()
        assertEquals(1, service.checkCalls)
        service.gate!!.complete(Unit)
        first.join()
        assertEquals(UpdateState.UpToDate, u.state.value)
    }

    @Test fun cancellingACheckRestoresThePreviousState() = runTest {
        service.checkOutcome = CheckOutcome.Available(release)
        val u = updates().also { it.check() }
        service.gate = CompletableDeferred()
        val job = launch { u.check() }
        runCurrent()
        assertEquals(UpdateState.Checking, u.state.value)
        job.cancel(); job.join()
        assertEquals(UpdateState.Available(available), u.state.value)
    }

    @Test fun downloadDoesNothingBeforeAnUpdateWasFound() = runTest {
        val u = updates().also { it.download() }
        assertEquals(0, service.prepareCalls)
        assertEquals(UpdateState.Idle, u.state.value)
    }

    @Test fun downloadShowsProgressThenReady() = runTest {
        service.checkOutcome = CheckOutcome.Available(release)
        service.prepareOutcome = PrepareOutcome.Ready(staged)
        service.progress = listOf(1000, 2500, 5000)
        val u = updates().also { it.check() }
        val seen = mutableListOf<UpdateState>()
        val collector = launch { u.state.collect { seen += it } }
        runCurrent()
        u.download()
        runCurrent()
        collector.cancel()
        assertEquals(UpdateState.Ready(available), u.state.value)
        assertTrue(seen.any { it == UpdateState.Downloading(available, 2500) })
    }

    @Test fun everyDownloadFailureMapsToItsOwnErrorAndCanBeRetried() = runTest {
        mapOf(
            PrepareFailure.Network to UpdateError.Network,
            PrepareFailure.InsufficientStorage to UpdateError.InsufficientStorage,
            PrepareFailure.ChecksumUnavailable to UpdateError.ChecksumUnavailable,
            PrepareFailure.ChecksumMismatch to UpdateError.ChecksumMismatch,
            PrepareFailure.SizeMismatch to UpdateError.SizeMismatch,
            PrepareFailure.PackageUnreadable to UpdateError.PackageUnreadable,
            PrepareFailure.PackageRejected to UpdateError.PackageRejected,
            PrepareFailure.Blocked to UpdateError.Blocked,
        ).forEach { (failure, error) ->
            service.checkOutcome = CheckOutcome.Available(release)
            service.prepareOutcome = PrepareOutcome.Failed(failure)
            val u = updates().also { it.check(); it.download() }
            assertEquals(UpdateState.Failed(error, available), u.state.value)
            service.prepareOutcome = PrepareOutcome.Ready(staged)
            u.download()
            assertEquals("retry after $failure", UpdateState.Ready(available), u.state.value)
        }
    }

    @Test fun cancellingADownloadReturnsToAvailable() = runTest {
        service.checkOutcome = CheckOutcome.Available(release)
        val u = updates().also { it.check() }
        service.gate = CompletableDeferred()
        val job = launch { u.download() }
        runCurrent()
        assertTrue(u.state.value is UpdateState.Downloading)
        job.cancel(); job.join()
        assertEquals(UpdateState.Available(available), u.state.value)
    }

    @Test fun installDoesNothingUntilAnUpdateIsReady() = runTest {
        service.checkOutcome = CheckOutcome.Available(release)
        val u = updates().also { it.check() }
        assertEquals(InstallRequest.NothingToInstall, u.install())
        assertEquals(0, installer.calls)
    }

    @Test fun installHandsTheVerifiedFileToTheInstaller() = runTest {
        val u = ready()
        assertEquals(InstallRequest.Started, u.install())
        assertEquals(1, installer.calls)
        assertEquals(UpdateState.WaitingForInstaller(available), u.state.value)
    }

    @Test fun missingInstallPermissionLeavesTheUpdateReadyToTryAgain() = runTest {
        val u = ready()
        installer.result = InstallStart.NeedsUnknownSourcesPermission
        assertEquals(InstallRequest.NeedsInstallPermission, u.install())
        assertEquals(UpdateState.Ready(available), u.state.value)
        installer.result = InstallStart.Started
        assertEquals(InstallRequest.Started, u.install())
        assertEquals(2, installer.calls)
    }

    @Test fun aFileThatChangedIsDiscardedAndNeverOfferedAgain() = runTest {
        val u = ready()
        installer.result = InstallStart.FileChanged
        u.install()
        assertEquals(UpdateState.Failed(UpdateError.FileChanged, available), u.state.value)
        assertEquals(1, service.discards)
        assertEquals(InstallRequest.NothingToInstall, u.install())
        assertEquals(1, installer.calls)
    }

    @Test fun anInstallerFailureIsReported() = runTest {
        val u = ready()
        installer.result = InstallStart.Failed
        u.install()
        assertEquals(UpdateState.Failed(UpdateError.InstallFailed, available), u.state.value)
        assertEquals(1, service.discards)
    }

    @Test fun theUserDecliningTheSystemConfirmationReturnsToReady() = runTest {
        val u = ready().also { it.install() }
        events.value = InstallEvent.Cancelled
        runCurrent()
        assertEquals(UpdateState.Ready(available), u.state.value)
    }

    @Test fun aSystemInstallFailureIsReported() = runTest {
        val u = ready().also { it.install() }
        events.value = InstallEvent.Failed(1)
        runCurrent()
        assertEquals(UpdateState.Failed(UpdateError.InstallFailed, available), u.state.value)
    }

    @Test fun installerEventsAreIgnoredWhenNothingIsWaiting() = runTest {
        val u = updates().also { it.check() }
        runCurrent()
        events.value = InstallEvent.Cancelled
        runCurrent()
        assertEquals(UpdateState.UpToDate, u.state.value)
        events.value = InstallEvent.Failed(1)
        runCurrent()
        assertEquals(UpdateState.UpToDate, u.state.value)
    }

    @Test fun anInstalledEventDoesNotDisturbTheWaitingState() = runTest {
        val u = ready().also { it.install() }
        events.value = InstallEvent.Installed
        runCurrent()
        assertEquals(UpdateState.WaitingForInstaller(available), u.state.value)
    }

    @Test fun checkingIsNotPossibleWhileTheInstallerIsOpen() = runTest {
        val u = ready().also { it.install() }
        u.check()
        assertEquals(1, service.checkCalls)
        assertEquals(UpdateState.WaitingForInstaller(available), u.state.value)
    }

    @Test fun aNewCheckDropsTheStagedFile() = runTest {
        val u = ready()
        service.checkOutcome = CheckOutcome.Available(release)
        u.check()
        assertEquals(UpdateState.Available(available), u.state.value)
        assertEquals(InstallRequest.NothingToInstall, u.install())
    }
}
