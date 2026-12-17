package dev.kamidanji.moon.core.updater

/** Where releases are published. The download URL is rebuilt from these values and compared exactly. */
data class UpdateSource(val owner: String, val repo: String) {
    init {
        require(owner.matches(Regex("[A-Za-z0-9-]{1,39}"))) { "invalid owner" }
        require(repo.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "invalid repo" }
    }

    val latestReleaseApiUrl: String get() = "https://api.github.com/repos/$owner/$repo/releases/latest"

    fun downloadUrl(tag: String, assetName: String): String =
        "https://github.com/$owner/$repo/releases/download/$tag/$assetName"

    companion object {
        val Moon = UpdateSource(owner = "KamiDanji", repo = "moon")
    }
}

data class ReleaseAsset(val name: String, val url: String, val sizeBytes: Long)

/** A release that passed every structural check. Nothing in here has been downloaded or trusted yet. */
data class ReleaseInfo(
    val tag: String,
    val version: AppVersion,
    /** Plain text only, control characters removed and length capped. Never rendered as markup. */
    val notes: String,
    val apk: ReleaseAsset,
    val checksum: ReleaseAsset,
) {
    companion object {
        const val MAX_APK_BYTES = 150L * 1024 * 1024
        const val MAX_CHECKSUM_BYTES = 1024L
        const val MAX_NOTES_CHARS = 4000
        const val MAX_RESPONSE_CHARS = 1_000_000

        fun apkName(version: AppVersion) = "moon-$version.apk"
        fun checksumName(version: AppVersion) = "${apkName(version)}.sha256"
    }
}

enum class InvalidReleaseReason {
    ResponseTooLarge, MalformedJson, BadTag, MissingApk, MissingChecksum, BadAssetUrl, BadAssetSize, DuplicateAsset,
}

enum class SkippedReleaseReason { Draft, Prerelease }

sealed interface ReleaseParseResult {
    data class Valid(val release: ReleaseInfo) : ReleaseParseResult
    /** A well-formed release that must not be offered (drafts and pre-releases). */
    data class Skipped(val reason: SkippedReleaseReason) : ReleaseParseResult
    data class Invalid(val reason: InvalidReleaseReason) : ReleaseParseResult
}
