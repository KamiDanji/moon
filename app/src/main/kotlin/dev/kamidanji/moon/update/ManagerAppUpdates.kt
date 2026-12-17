package dev.kamidanji.moon.update

import dev.kamidanji.moon.core.common.AppUpdates
import dev.kamidanji.moon.core.common.AvailableUpdate
import dev.kamidanji.moon.core.common.InstallRequest
import dev.kamidanji.moon.core.common.UpdateError
import dev.kamidanji.moon.core.common.UpdateState
import dev.kamidanji.moon.core.updater.ApkInstaller
import dev.kamidanji.moon.core.updater.CheckFailure
import dev.kamidanji.moon.core.updater.CheckOutcome
import dev.kamidanji.moon.core.updater.InstallStart
import dev.kamidanji.moon.core.updater.PackageInspector
import dev.kamidanji.moon.core.updater.PrepareFailure
import dev.kamidanji.moon.core.updater.PrepareOutcome
import dev.kamidanji.moon.core.updater.ReleaseInfo
import dev.kamidanji.moon.core.updater.StagedUpdate
import dev.kamidanji.moon.core.updater.UpdateService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Connects the Settings-facing [AppUpdates] to the updater and the system installer, and keeps the visible state.
 *
 * One step runs at a time: a call made while a check, download or hand-off is in progress is ignored. Leaving
 * Settings cancels a running check/download; the state then returns to what it was and the downloaded file is
 * deleted by the manager.
 */
class ManagerAppUpdates(
    private val service: UpdateService,
    private val installer: ApkInstaller,
    inspector: PackageInspector,
    installEvents: StateFlow<InstallEvent?>,
    scope: CoroutineScope,
) : AppUpdates {
    override val currentVersion: String = inspector.installed()?.versionName.orEmpty()

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = _state.asStateFlow()

    private var release: ReleaseInfo? = null
    private var staged: StagedUpdate? = null

    init {
        // The installer reports back asynchronously, possibly after Settings was left and re-entered.
        scope.launch {
            installEvents.collect { event ->
                val waiting = _state.value as? UpdateState.WaitingForInstaller ?: return@collect
                when (event) {
                    InstallEvent.Cancelled -> _state.value = UpdateState.Ready(waiting.update)
                    is InstallEvent.Failed -> _state.value = UpdateState.Failed(UpdateError.InstallFailed, waiting.update)
                    InstallEvent.Installed, null -> Unit
                }
            }
        }
    }

    private fun isBusy() = _state.value is UpdateState.Checking || _state.value is UpdateState.Downloading

    override suspend fun check() {
        if (isBusy() || _state.value is UpdateState.WaitingForInstaller) return
        val before = _state.value
        _state.value = UpdateState.Checking
        try {
            when (val outcome = service.check(currentVersion)) {
                CheckOutcome.UpToDate -> { release = null; staged = null; _state.value = UpdateState.UpToDate }
                is CheckOutcome.Available -> {
                    release = outcome.release
                    staged = null
                    _state.value = UpdateState.Available(outcome.release.toAvailable())
                }
                is CheckOutcome.Failed -> _state.value = UpdateState.Failed(outcome.failure.toError())
            }
        } catch (e: CancellationException) {
            _state.value = before
            throw e
        }
    }

    override suspend fun download() {
        val target = release ?: return
        val shown = when (val s = _state.value) {
            is UpdateState.Available -> s.update
            is UpdateState.Failed -> s.update ?: return
            else -> return
        }
        _state.value = UpdateState.Downloading(shown, 0)
        try {
            when (val outcome = service.prepare(target) { bytes -> _state.value = UpdateState.Downloading(shown, bytes) }) {
                is PrepareOutcome.Ready -> { staged = outcome.update; _state.value = UpdateState.Ready(shown) }
                is PrepareOutcome.Failed -> _state.value = UpdateState.Failed(outcome.failure.toError(), shown)
            }
        } catch (e: CancellationException) {
            _state.value = UpdateState.Available(shown)
            throw e
        }
    }

    override suspend fun install(): InstallRequest {
        val ready = _state.value as? UpdateState.Ready ?: return InstallRequest.NothingToInstall
        val file = staged ?: return InstallRequest.NothingToInstall
        return when (installer.install(file)) {
            InstallStart.Started -> { _state.value = UpdateState.WaitingForInstaller(ready.update); InstallRequest.Started }
            InstallStart.NeedsUnknownSourcesPermission -> InstallRequest.NeedsInstallPermission
            InstallStart.FileChanged -> { fail(UpdateError.FileChanged, ready.update); InstallRequest.Started }
            InstallStart.Failed -> { fail(UpdateError.InstallFailed, ready.update); InstallRequest.Started }
        }
    }

    private fun fail(error: UpdateError, update: AvailableUpdate) {
        // A file that failed to install is not offered again; the next attempt downloads and verifies from scratch.
        service.discard()
        staged = null
        _state.value = UpdateState.Failed(error, update)
    }

    private fun ReleaseInfo.toAvailable() = AvailableUpdate(version.toString(), notes, apk.sizeBytes)

    private fun CheckFailure.toError() = when (this) {
        CheckFailure.Network -> UpdateError.Network
        CheckFailure.RateLimited -> UpdateError.RateLimited
        CheckFailure.ServerError -> UpdateError.ServerError
        CheckFailure.InvalidRelease -> UpdateError.InvalidRelease
        CheckFailure.InstalledVersionUnreadable -> UpdateError.InstalledVersionUnreadable
        CheckFailure.Blocked -> UpdateError.Blocked
    }

    private fun PrepareFailure.toError() = when (this) {
        PrepareFailure.Network -> UpdateError.Network
        PrepareFailure.InsufficientStorage -> UpdateError.InsufficientStorage
        PrepareFailure.ChecksumUnavailable -> UpdateError.ChecksumUnavailable
        PrepareFailure.ChecksumMismatch -> UpdateError.ChecksumMismatch
        PrepareFailure.SizeMismatch -> UpdateError.SizeMismatch
        PrepareFailure.PackageUnreadable -> UpdateError.PackageUnreadable
        PrepareFailure.PackageRejected -> UpdateError.PackageRejected
        PrepareFailure.Blocked -> UpdateError.Blocked
    }
}
