package dev.kamidanji.moon.core.common

import kotlinx.coroutines.flow.StateFlow

/**
 * The app-update surface the Settings screen may use. It is implemented in the app module on top of
 * `core:updater`, so a feature never sees the network, files or the installer.
 *
 * Nothing happens by itself: every step (check, download, install) starts from an explicit user action, and the
 * system installer asks for its own confirmation before anything is replaced. No cycle data is involved.
 */
interface AppUpdates {
    /** The installed version name, for display. */
    val currentVersion: String

    val state: StateFlow<UpdateState>

    /** Asks GitHub whether a newer release exists. Ignored while another step is running. */
    suspend fun check()

    /** Downloads and verifies the update found by [check]. Cancelling the coroutine stops it and deletes the file. */
    suspend fun download()

    /** Hands the verified update to the system installer. */
    suspend fun install(): InstallRequest
}

/** A newer release that was found. [notes] is plain text. */
data class AvailableUpdate(val version: String, val notes: String, val sizeBytes: Long)

enum class UpdateError {
    Network, RateLimited, ServerError, InvalidRelease, InstalledVersionUnreadable, Blocked,
    InsufficientStorage, ChecksumUnavailable, ChecksumMismatch, SizeMismatch, PackageUnreadable, PackageRejected,
    FileChanged, InstallFailed,
}

sealed interface UpdateState {
    /** Nothing has been checked yet in this session. */
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val update: AvailableUpdate) : UpdateState
    data class Downloading(val update: AvailableUpdate, val downloadedBytes: Long) : UpdateState
    /** Downloaded and verified (checksum, package name, version and signing certificate). */
    data class Ready(val update: AvailableUpdate) : UpdateState
    /** The system installer has the update and is asking the user to confirm. */
    data class WaitingForInstaller(val update: AvailableUpdate) : UpdateState
    /** [update] is set when a download of it can simply be retried. */
    data class Failed(val error: UpdateError, val update: AvailableUpdate? = null) : UpdateState
}

enum class InstallRequest {
    /** The system confirmation is now showing (or about to). */
    Started,
    /** Android does not yet allow Moon to install apps: send the user to that system setting first. */
    NeedsInstallPermission,
    /** Nothing was ready to install. */
    NothingToInstall,
}
