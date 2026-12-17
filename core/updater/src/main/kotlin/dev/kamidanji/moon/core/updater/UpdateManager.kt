package dev.kamidanji.moon.core.updater

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Reads package facts through Android. Implemented in the app; the decisions stay in [PackageVerifier]. */
interface PackageInspector {
    /** Facts about the running app, or null if they cannot be read. */
    fun installed(): PackageFacts?
    /** Facts about the APK at [file] (including its signing certificates), or null if it is not a readable APK. */
    fun archive(file: File): PackageFacts?
}

/** A downloaded APK that passed the checksum and package checks. [sha256] is re-checked when it is installed. */
data class StagedUpdate(val file: File, val sha256: String, val version: AppVersion)

sealed interface InstallStart {
    /** The system installer now owns the flow (it will ask the user to confirm). */
    data object Started : InstallStart
    /** "Install unknown apps" is not allowed for Moon yet; the UI must send the user to the system setting. */
    data object NeedsUnknownSourcesPermission : InstallStart
    data object FileChanged : InstallStart
    data object Failed : InstallStart
}

interface ApkInstaller {
    suspend fun install(update: StagedUpdate): InstallStart
}

enum class CheckFailure { Network, RateLimited, ServerError, InvalidRelease, InstalledVersionUnreadable, Blocked }

sealed interface CheckOutcome {
    data object UpToDate : CheckOutcome
    data class Available(val release: ReleaseInfo) : CheckOutcome
    data class Failed(val failure: CheckFailure) : CheckOutcome
}

enum class PrepareFailure {
    Network, InsufficientStorage, ChecksumUnavailable, ChecksumMismatch, SizeMismatch, PackageUnreadable, PackageRejected, Blocked,
}

sealed interface PrepareOutcome {
    data class Ready(val update: StagedUpdate) : PrepareOutcome
    data class Failed(val failure: PrepareFailure, val rejection: PackageRejection? = null) : PrepareOutcome
}

/** What the app needs from the update flow; [UpdateManager] is the real implementation. */
interface UpdateService {
    suspend fun check(installedVersionName: String): CheckOutcome
    suspend fun prepare(release: ReleaseInfo, onProgress: (Long) -> Unit = {}): PrepareOutcome
    fun discard()
}

/**
 * Orchestrates "is there a newer release" and "download and verify it". It never installs anything itself and
 * never keeps an unverified file: every failure path deletes what it wrote.
 *
 * [workDir] must be private to the app (its cache directory). It is emptied before every download, so at most one
 * staged APK exists at a time.
 */
class UpdateManager(
    private val client: UpdateHttpClient,
    private val source: UpdateSource,
    private val inspector: PackageInspector,
    private val workDir: File,
    private val freeSpace: (File) -> Long = { it.usableSpace },
) : UpdateService {
    override suspend fun check(installedVersionName: String): CheckOutcome {
        val response = client.getText(source.latestReleaseApiUrl, "application/vnd.github+json", ReleaseInfo.MAX_RESPONSE_CHARS)
        return when (response) {
            is FetchResult.Failure -> when (response.error.kind) {
                FetchErrorKind.NotFound -> CheckOutcome.UpToDate // no release has been published yet
                FetchErrorKind.RateLimited -> CheckOutcome.Failed(CheckFailure.RateLimited)
                FetchErrorKind.HttpError -> CheckOutcome.Failed(CheckFailure.ServerError)
                FetchErrorKind.TooLarge, FetchErrorKind.SizeMismatch -> CheckOutcome.Failed(CheckFailure.InvalidRelease)
                FetchErrorKind.BlockedUrl, FetchErrorKind.TooManyRedirects -> CheckOutcome.Failed(CheckFailure.Blocked)
                FetchErrorKind.Network -> CheckOutcome.Failed(CheckFailure.Network)
            }
            is FetchResult.Success -> when (val status = UpdateChecker.evaluate(installedVersionName, response.value, source)) {
                UpdateStatus.UpToDate -> CheckOutcome.UpToDate
                is UpdateStatus.Available -> CheckOutcome.Available(status.release)
                UpdateStatus.InstalledVersionUnreadable -> CheckOutcome.Failed(CheckFailure.InstalledVersionUnreadable)
                is UpdateStatus.InvalidRelease -> CheckOutcome.Failed(CheckFailure.InvalidRelease)
            }
        }
    }

    /** Downloads [release], then verifies checksum, then package identity/version/signer. */
    override suspend fun prepare(release: ReleaseInfo, onProgress: (Long) -> Unit): PrepareOutcome = withContext(Dispatchers.IO) {
        discard()
        if (!workDir.mkdirs() && !workDir.isDirectory) return@withContext PrepareOutcome.Failed(PrepareFailure.InsufficientStorage)
        if (freeSpace(workDir) < release.apk.sizeBytes + SPACE_MARGIN_BYTES) {
            return@withContext PrepareOutcome.Failed(PrepareFailure.InsufficientStorage)
        }

        val checksumText = when (val r = client.getText(release.checksum.url, "text/plain", ReleaseInfo.MAX_CHECKSUM_BYTES.toInt())) {
            is FetchResult.Success -> r.value
            is FetchResult.Failure -> return@withContext PrepareOutcome.Failed(failureFor(r.error))
        }
        val expected = Sha256.parseChecksumFile(checksumText, release.apk.name)
            ?: return@withContext PrepareOutcome.Failed(PrepareFailure.ChecksumUnavailable)

        val part = File(workDir, release.apk.name + ".part")
        val target = File(workDir, release.apk.name)
        var keep = false // true only once the file is fully verified; every other exit deletes what was written
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val fetched = try {
                DigestOutputStream(FileOutputStream(part), digest).use { sink ->
                    client.download(release.apk.url, sink, release.apk.sizeBytes, onProgress)
                }
            } catch (e: IOException) {
                return@withContext PrepareOutcome.Failed(PrepareFailure.InsufficientStorage)
            }
            if (fetched is FetchResult.Failure) return@withContext PrepareOutcome.Failed(failureFor(fetched.error))

            val actual = Sha256.hex(digest.digest())
            if (!Sha256.matches(expected, actual)) return@withContext PrepareOutcome.Failed(PrepareFailure.ChecksumMismatch)
            if (!part.renameTo(target)) return@withContext PrepareOutcome.Failed(PrepareFailure.InsufficientStorage)

            val installed = inspector.installed()
            val candidate = inspector.archive(target)
            if (installed == null || candidate == null) return@withContext PrepareOutcome.Failed(PrepareFailure.PackageUnreadable)
            when (val check = PackageVerifier.check(installed, candidate, release.version)) {
                PackageCheck.Ok -> PrepareOutcome.Ready(StagedUpdate(target, actual, release.version)).also { keep = true }
                is PackageCheck.Rejected -> PrepareOutcome.Failed(PrepareFailure.PackageRejected, check.reason)
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            if (!keep) { part.delete(); target.delete() }
        }
    }

    /** Deletes any staged or partial download. Safe to call at any time. */
    override fun discard() {
        workDir.listFiles()?.forEach { it.delete() }
    }

    private fun failureFor(error: FetchError): PrepareFailure = when (error.kind) {
        FetchErrorKind.SizeMismatch, FetchErrorKind.TooLarge -> PrepareFailure.SizeMismatch
        FetchErrorKind.BlockedUrl, FetchErrorKind.TooManyRedirects -> PrepareFailure.Blocked
        else -> PrepareFailure.Network
    }

    private companion object {
        const val SPACE_MARGIN_BYTES = 16L * 1024 * 1024
    }
}
