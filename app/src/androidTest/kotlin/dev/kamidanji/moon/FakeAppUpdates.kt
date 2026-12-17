package dev.kamidanji.moon

import dev.kamidanji.moon.core.common.AppUpdates
import dev.kamidanji.moon.core.common.AvailableUpdate
import dev.kamidanji.moon.core.common.InstallRequest
import dev.kamidanji.moon.core.common.UpdateState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A scripted update source for UI tests and screenshots: no network, no installer. */
class FakeAppUpdates(override val currentVersion: String = "0.1.0") : AppUpdates {
    val update = AvailableUpdate(
        version = "0.2.0",
        notes = "• Adds the update checker.\n• Small fixes to the calendar.",
        sizeBytes = 14_300_000,
    )
    val stateFlow = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = stateFlow

    var checkResult: UpdateState = UpdateState.UpToDate
    var downloadResult: UpdateState = UpdateState.Ready(update)
    var installRequest = InstallRequest.Started
    var checks = 0
    var downloads = 0
    var installs = 0

    override suspend fun check() { checks++; stateFlow.value = checkResult }
    override suspend fun download() { downloads++; stateFlow.value = downloadResult }
    override suspend fun install(): InstallRequest {
        installs++
        if (installRequest == InstallRequest.Started) stateFlow.value = UpdateState.WaitingForInstaller(update)
        return installRequest
    }
}
