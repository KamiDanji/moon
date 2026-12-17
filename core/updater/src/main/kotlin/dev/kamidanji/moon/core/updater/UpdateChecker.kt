package dev.kamidanji.moon.core.updater

/** Outcome of comparing a parsed release with the installed version. */
sealed interface UpdateStatus {
    data object UpToDate : UpdateStatus
    data class Available(val release: ReleaseInfo) : UpdateStatus
    /** The installed version name is not a plain `major.minor.patch`, so no comparison is possible. */
    data object InstalledVersionUnreadable : UpdateStatus
    /** The server response is unusable (malformed or fails a structural check). */
    data class InvalidRelease(val reason: InvalidReleaseReason) : UpdateStatus
}

object UpdateChecker {
    /**
     * Turns the raw GitHub response into an [UpdateStatus]. Drafts and pre-releases count as "nothing newer".
     * An older or equal release is "up to date": the app never offers a downgrade.
     */
    fun evaluate(installedVersionName: String, responseBody: String, source: UpdateSource): UpdateStatus {
        val installed = AppVersion.parse(installedVersionName) ?: return UpdateStatus.InstalledVersionUnreadable
        return when (val parsed = ReleaseParser.parse(responseBody, source)) {
            is ReleaseParseResult.Invalid -> UpdateStatus.InvalidRelease(parsed.reason)
            is ReleaseParseResult.Skipped -> UpdateStatus.UpToDate
            is ReleaseParseResult.Valid ->
                if (parsed.release.version > installed) UpdateStatus.Available(parsed.release) else UpdateStatus.UpToDate
        }
    }
}
