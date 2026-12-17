package dev.kamidanji.moon

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.kamidanji.moon.core.updater.AppVersion
import dev.kamidanji.moon.core.updater.InstallStart
import dev.kamidanji.moon.core.updater.PackageCheck
import dev.kamidanji.moon.core.updater.PackageRejection
import dev.kamidanji.moon.core.updater.PackageVerifier
import dev.kamidanji.moon.core.updater.Sha256
import dev.kamidanji.moon.core.updater.StagedUpdate
import dev.kamidanji.moon.update.AndroidPackageInspector
import dev.kamidanji.moon.update.InstallEvent
import dev.kamidanji.moon.update.InstallEvents
import dev.kamidanji.moon.update.PackageInstallerApkInstaller
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Exercises the Android half of the updater on a real package manager: reading versions and signing certificates
 * from the installed app and from an APK file, and the PackageInstaller hand-off. Nothing here touches the
 * network, and no update is ever actually installed (the system confirmation is cancelled).
 */
class UpdateAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val inspector = AndroidPackageInspector(context)
    private val installer = PackageInstallerApkInstaller(context)
    private val installerWithoutPermission = PackageInstallerApkInstaller(context) { false }
    private lateinit var work: File

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }

    @Before fun setUp() {
        work = File(context.cacheDir, "update-test").apply { deleteRecursively(); mkdirs() }
        InstallEvents.clear()
    }

    @After fun tearDown() {
        work.deleteRecursively()
        context.packageManager.packageInstaller.mySessions.forEach { context.packageManager.packageInstaller.abandonSession(it.sessionId) }
    }

    private fun copyOwnApk(name: String = "own.apk"): File =
        File(work, name).also { File(context.applicationInfo.sourceDir).copyTo(it) }

    @Test fun readsTheInstalledAppsIdentityVersionAndSigner() {
        val facts = assertNotNull_(inspector.installed())
        assertEquals(context.packageName, facts.packageName)
        assertTrue("versionName '${facts.versionName}' must be a plain x.y.z", AppVersion.parse(facts.versionName) != null)
        assertTrue(facts.versionCode >= 1)
        assertTrue("at least one signer", facts.signerSha256.isNotEmpty())
        facts.signerSha256.forEach { assertTrue("'$it' is a SHA-256 hex digest", it.matches(Regex("[0-9a-f]{64}"))) }
    }

    @Test fun anApkFileReportsTheSameFactsAsTheInstalledApp() {
        val installed = assertNotNull_(inspector.installed())
        val archive = assertNotNull_(inspector.archive(copyOwnApk()))
        assertEquals(installed, archive)
    }

    @Test fun theSamePackageIsNeverOfferedAsAnUpdateToItself() {
        val installed = assertNotNull_(inspector.installed())
        val archive = assertNotNull_(inspector.archive(copyOwnApk()))
        val v = AppVersion.parse(installed.versionName)!!
        assertEquals(PackageCheck.Rejected(PackageRejection.NotNewer), PackageVerifier.check(installed, archive, v))
        // A genuinely newer build signed by the same key would pass the signer check; only the version rule applies here.
        val newer = archive.copy(versionName = AppVersion(v.major, v.minor, v.patch + 1).toString(), versionCode = installed.versionCode + 1)
        assertEquals(PackageCheck.Ok, PackageVerifier.check(installed, newer, AppVersion.parse(newer.versionName)!!))
    }

    @Test fun anApkWithADifferentSignerIsRejected() {
        val installed = assertNotNull_(inspector.installed())
        val archive = assertNotNull_(inspector.archive(copyOwnApk()))
        val forged = archive.copy(versionName = "99.0.0", versionCode = 99, signerSha256 = setOf("bb".repeat(32)))
        assertEquals(PackageCheck.Rejected(PackageRejection.SignerMismatch), PackageVerifier.check(installed, forged, AppVersion(99, 0, 0)))
    }

    @Test fun unreadableFilesAreNullNotCrashes() {
        assertNull(inspector.archive(File(work, "missing.apk")))
        assertNull(inspector.archive(File(work, "empty.apk").apply { writeBytes(ByteArray(0)) }))
        assertNull(inspector.archive(File(work, "garbage.apk").apply { writeBytes(ByteArray(4096) { it.toByte() }) }))
        val truncated = File(work, "truncated.apk").apply { writeBytes(File(context.applicationInfo.sourceDir).readBytes().copyOf(2048)) }
        assertNull(inspector.archive(truncated))
    }

    @Test fun installingNeedsTheUnknownSourcesPermissionFirst() {
        val apk = copyOwnApk()
        val update = StagedUpdate(apk, Sha256.digestHex(apk.readBytes()), AppVersion(0, 1, 1))
        assertEquals(InstallStart.NeedsUnknownSourcesPermission, runBlocking { installerWithoutPermission.install(update) })
        assertTrue(context.packageManager.packageInstaller.mySessions.isEmpty())
        assertTrue(installer.unknownSourcesSettingsIntent().data.toString().endsWith(context.packageName))
    }

    @Test fun aFileThatChangedAfterVerificationIsNeverCommitted() {
        assumeInstallsAllowed()
        val apk = copyOwnApk()
        val update = StagedUpdate(apk, Sha256.digestHex(ByteArray(3)), AppVersion(0, 1, 1)) // not this file's hash
        assertEquals(InstallStart.FileChanged, runBlocking { installer.install(update) })
        assertTrue("session must be abandoned", context.packageManager.packageInstaller.mySessions.isEmpty())
        assertNull(InstallEvents.last.value)
    }

    @Test fun committingOpensTheSystemConfirmationAndCancellingIsReported() {
        assumeInstallsAllowed()
        val apk = copyOwnApk()
        val update = StagedUpdate(apk, Sha256.digestHex(apk.readBytes()), AppVersion(0, 1, 1))
        assertEquals(InstallStart.Started, runBlocking { installer.install(update) })
        // The receiver launches the system's own confirmation screen; dismiss it like a user pressing Back.
        val deadline = System.currentTimeMillis() + 30_000
        while (InstallEvents.last.value == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(2_000)
            shell("input keyevent 4")
        }
        assertEquals(InstallEvent.Cancelled, InstallEvents.last.value)
    }

    /**
     * Changing the REQUEST_INSTALL_PACKAGES app-op makes Android kill the app, so a test cannot grant it to itself.
     * Grant it from outside first (`adb shell appops set dev.kamidanji.moon REQUEST_INSTALL_PACKAGES allow`);
     * otherwise these tests are skipped, not failed.
     */
    private fun assumeInstallsAllowed() = assumeTrue("install permission not granted from outside", installer.canRequestInstalls())

    private fun <T : Any> assertNotNull_(value: T?): T { assertNotNull(value); return value!! }
}
