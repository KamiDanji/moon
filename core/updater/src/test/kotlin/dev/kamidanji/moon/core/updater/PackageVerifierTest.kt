package dev.kamidanji.moon.core.updater

import org.junit.Assert.assertEquals
import org.junit.Test

class PackageVerifierTest {
    private val signer = "aa".repeat(32)
    private val other = "bb".repeat(32)
    private val installed = PackageFacts("dev.kamidanji.moon", "1.0.0", 10, setOf(signer))
    private val advertised = AppVersion(1, 1, 0)
    private val good = installed.copy(versionName = "1.1.0", versionCode = 11)

    private fun check(candidate: PackageFacts, inst: PackageFacts = installed, adv: AppVersion = advertised) =
        PackageVerifier.check(inst, candidate, adv)

    private fun rejected(reason: PackageRejection) = PackageCheck.Rejected(reason)

    @Test fun acceptsANewerPackageWithTheSameSigner() = assertEquals(PackageCheck.Ok, check(good))

    @Test fun rejectsAnotherApplicationId() =
        assertEquals(rejected(PackageRejection.WrongPackage), check(good.copy(packageName = "dev.evil.moon")))

    @Test fun rejectsAVersionThatIsNotWhatTheReleaseAdvertised() =
        assertEquals(rejected(PackageRejection.VersionMismatch), check(good.copy(versionName = "1.2.0"), adv = advertised))

    @Test fun rejectsSameOrOlderVersionNames() {
        assertEquals(rejected(PackageRejection.NotNewer), check(good.copy(versionName = "1.0.0"), adv = AppVersion(1, 0, 0)))
        assertEquals(rejected(PackageRejection.NotNewer), check(good.copy(versionName = "0.9.0"), adv = AppVersion(0, 9, 0)))
    }

    @Test fun rejectsNonIncreasingVersionCodes() {
        assertEquals(rejected(PackageRejection.VersionCodeNotNewer), check(good.copy(versionCode = 10)))
        assertEquals(rejected(PackageRejection.VersionCodeNotNewer), check(good.copy(versionCode = 3)))
    }

    @Test fun rejectsUnreadableVersionNames() {
        assertEquals(rejected(PackageRejection.UnreadableVersion), check(good.copy(versionName = "1.1.0-beta")))
        assertEquals(rejected(PackageRejection.UnreadableVersion), check(good, inst = installed.copy(versionName = "dev")))
    }

    @Test fun rejectsADifferentSigner() {
        assertEquals(rejected(PackageRejection.SignerMismatch), check(good.copy(signerSha256 = setOf(other))))
        assertEquals(rejected(PackageRejection.SignerMismatch), check(good.copy(signerSha256 = setOf(signer, other))))
        assertEquals(rejected(PackageRejection.SignerMismatch), check(good, inst = installed.copy(signerSha256 = setOf(signer, other))))
    }

    @Test fun anEmptySignerSetIsNeverAMatch() {
        assertEquals(rejected(PackageRejection.NoSigner), check(good.copy(signerSha256 = emptySet())))
        assertEquals(rejected(PackageRejection.NoSigner), check(good, inst = installed.copy(signerSha256 = emptySet())))
        assertEquals(rejected(PackageRejection.NoSigner), check(good.copy(signerSha256 = emptySet()), inst = installed.copy(signerSha256 = emptySet())))
    }

    @Test fun signerComparisonIgnoresCaseAndOrder() {
        val a = signer.uppercase(); val b = other
        assertEquals(PackageCheck.Ok, check(good.copy(signerSha256 = setOf(b, signer.uppercase())), inst = installed.copy(signerSha256 = setOf(signer, b.uppercase()))))
        assertEquals(PackageCheck.Ok, check(good.copy(signerSha256 = setOf(a))))
    }
}
