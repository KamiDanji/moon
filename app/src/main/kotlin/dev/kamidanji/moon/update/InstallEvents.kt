package dev.kamidanji.moon.update

import android.content.pm.PackageInstaller
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the system installer reported for the last install attempt (process-local, never persisted). */
sealed interface InstallEvent {
    /** The update was installed. The app process is normally replaced right after, so this is rarely observed. */
    data object Installed : InstallEvent
    /** The user dismissed the system confirmation. */
    data object Cancelled : InstallEvent
    data class Failed(val statusCode: Int) : InstallEvent
}

object InstallEvents {
    private val _last = MutableStateFlow<InstallEvent?>(null)
    val last: StateFlow<InstallEvent?> = _last.asStateFlow()

    fun publish(event: InstallEvent) { _last.value = event }
    fun clear() { _last.value = null }

    fun fromStatus(status: Int): InstallEvent = when (status) {
        PackageInstaller.STATUS_SUCCESS -> InstallEvent.Installed
        PackageInstaller.STATUS_FAILURE_ABORTED -> InstallEvent.Cancelled
        else -> InstallEvent.Failed(status)
    }
}
