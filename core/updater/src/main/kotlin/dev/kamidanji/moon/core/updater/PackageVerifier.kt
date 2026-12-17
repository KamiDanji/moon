package dev.kamidanji.moon.core.updater

/**
 * What we read from an APK (the installed app, or a downloaded archive) via Android. Gathering these facts is
 * platform code; deciding whether they are acceptable is pure logic, so it lives here and is fully unit-tested.
 */
data class PackageFacts(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    /** SHA-256 hex digests of every signing certificate. Must be non-empty to be trusted. */
    val signerSha256: Set<String>,
)

enum class PackageRejection {
    WrongPackage, UnreadableVersion, VersionMismatch, NotNewer, VersionCodeNotNewer, NoSigner, SignerMismatch,
}

sealed interface PackageCheck {
    data object Ok : PackageCheck
    data class Rejected(val reason: PackageRejection) : PackageCheck
}

object PackageVerifier {
    /**
     * Decides whether [candidate] (the downloaded APK) may replace [installed]:
     *  - same application id,
     *  - the APK's own version equals the release version we advertised,
     *  - strictly newer by versionName *and* versionCode (Android refuses downgrades anyway),
     *  - signed by exactly the same certificate set as the installed app.
     * An empty signer set on either side is a rejection, never a match.
     */
    fun check(installed: PackageFacts, candidate: PackageFacts, advertised: AppVersion): PackageCheck {
        if (candidate.packageName != installed.packageName) return rejected(PackageRejection.WrongPackage)
        val installedVersion = AppVersion.parse(installed.versionName)
        val candidateVersion = AppVersion.parse(candidate.versionName)
        if (installedVersion == null || candidateVersion == null) return rejected(PackageRejection.UnreadableVersion)
        if (candidateVersion != advertised) return rejected(PackageRejection.VersionMismatch)
        if (candidateVersion <= installedVersion) return rejected(PackageRejection.NotNewer)
        if (candidate.versionCode <= installed.versionCode) return rejected(PackageRejection.VersionCodeNotNewer)
        val installedSigners = installed.signerSha256.map { it.lowercase() }.toSet()
        val candidateSigners = candidate.signerSha256.map { it.lowercase() }.toSet()
        if (installedSigners.isEmpty() || candidateSigners.isEmpty()) return rejected(PackageRejection.NoSigner)
        if (installedSigners != candidateSigners) return rejected(PackageRejection.SignerMismatch)
        return PackageCheck.Ok
    }

    private fun rejected(reason: PackageRejection) = PackageCheck.Rejected(reason)
}
