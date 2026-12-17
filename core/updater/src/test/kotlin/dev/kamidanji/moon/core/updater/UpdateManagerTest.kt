package dev.kamidanji.moon.core.updater

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UpdateManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val source = UpdateSource.Moon
    private val signer = "aa".repeat(32)
    private val installed = PackageFacts("dev.kamidanji.moon", "1.0.0", 1, setOf(signer))
    private val apkBytes = ByteArray(300_000) { (it % 251).toByte() }
    private val apkUrl = source.downloadUrl("v1.1.0", "moon-1.1.0.apk")
    private val sumUrl = source.downloadUrl("v1.1.0", "moon-1.1.0.apk.sha256")
    private val storageUrl = "https://release-assets.githubusercontent.com/x/y?sig=z"

    private class FakeInspector(var installed: PackageFacts?, var archive: PackageFacts?) : PackageInspector {
        var archiveCalls = 0
        override fun installed() = installed
        override fun archive(file: File): PackageFacts? { archiveCalls++; check(file.isFile); return archive }
    }

    private lateinit var inspector: FakeInspector
    private lateinit var net: FakeNetwork
    private lateinit var work: File

    private fun latestJson(tag: String = "v1.1.0", size: Long = apkBytes.size.toLong(), draft: Boolean = false): String {
        val v = tag.removePrefix("v")
        fun a(n: String, sz: Long) = """{"name":"$n","size":$sz,"browser_download_url":"${source.downloadUrl(tag, n)}"}"""
        return """{"tag_name":"$tag","draft":$draft,"prerelease":false,"body":"Fixes","assets":[${a("moon-$v.apk", size)},${a("moon-$v.apk.sha256", 90)}]}"""
    }

    private fun setup(json: String = latestJson(), sum: String = Sha256.digestHex(apkBytes) + "  moon-1.1.0.apk\n", freeSpace: Long = Long.MAX_VALUE): UpdateManager {
        inspector = FakeInspector(installed, installed.copy(versionName = "1.1.0", versionCode = 2))
        net = FakeNetwork().apply {
            text(source.latestReleaseApiUrl, json)
            text(sumUrl, sum)
            redirect(apkUrl, storageUrl)
            bytes(storageUrl, apkBytes)
        }
        work = File(tmp.root, "updates")
        return UpdateManager(net.client(), source, inspector, work) { freeSpace }
    }

    private fun release(m: UpdateManager) = (runBlocking { m.check("1.0.0") } as CheckOutcome.Available).release
    private fun prepare(m: UpdateManager, r: ReleaseInfo = release(m)) = runBlocking { m.prepare(r) }
    private fun failed(o: PrepareOutcome) = o as PrepareOutcome.Failed
    private fun leftovers() = work.listFiles().orEmpty().map { it.name }

    // ---- check ----

    @Test fun checkReportsAnAvailableUpdate() {
        assertEquals(AppVersion(1, 1, 0), release(setup()).version)
    }

    @Test fun checkReportsUpToDate() {
        val m = setup()
        assertEquals(CheckOutcome.UpToDate, runBlocking { m.check("1.1.0") })
        assertEquals(CheckOutcome.UpToDate, runBlocking { m.check("2.0.0") })
        assertEquals(CheckOutcome.UpToDate, runBlocking { setup(latestJson(draft = true)).check("1.0.0") })
    }

    @Test fun noPublishedReleaseIsNotAnError() {
        val m = setup().also { net.status(source.latestReleaseApiUrl, 404) }
        assertEquals(CheckOutcome.UpToDate, runBlocking { m.check("1.0.0") })
    }

    @Test fun checkFailuresAreClassified() {
        fun outcome(prep: FakeNetwork.() -> Unit): CheckOutcome { val m = setup(); net.prep(); return runBlocking { m.check("1.0.0") } }
        assertEquals(CheckOutcome.Failed(CheckFailure.RateLimited), outcome { status(source.latestReleaseApiUrl, 429) })
        assertEquals(CheckOutcome.Failed(CheckFailure.ServerError), outcome { status(source.latestReleaseApiUrl, 503) })
        assertEquals(CheckOutcome.Failed(CheckFailure.Network), outcome { fail(source.latestReleaseApiUrl) })
        assertEquals(CheckOutcome.Failed(CheckFailure.InvalidRelease), outcome { text(source.latestReleaseApiUrl, "<html>") })
        assertEquals(CheckOutcome.Failed(CheckFailure.Blocked), outcome { redirect(source.latestReleaseApiUrl, "https://evil.example/") })
        assertEquals(CheckOutcome.Failed(CheckFailure.InstalledVersionUnreadable), runBlocking { setup().check("dev") })
    }

    // ---- prepare ----

    @Test fun preparesAVerifiedUpdate() {
        val m = setup()
        val progress = mutableListOf<Long>()
        val ready = (runBlocking { m.prepare(release(m)) { progress += it } } as PrepareOutcome.Ready).update
        assertEquals(AppVersion(1, 1, 0), ready.version)
        assertEquals(Sha256.digestHex(apkBytes), ready.sha256)
        assertTrue(apkBytes.contentEquals(ready.file.readBytes()))
        assertEquals(work, ready.file.parentFile)
        assertEquals(listOf("moon-1.1.0.apk"), leftovers())
        assertEquals(apkBytes.size.toLong(), progress.last())
    }

    @Test fun aWrongChecksumDeletesEverything() {
        val m = setup(sum = "0".repeat(64))
        assertEquals(PrepareFailure.ChecksumMismatch, failed(prepare(m)).failure)
        assertEquals(emptyList<String>(), leftovers())
        assertEquals(0, inspector.archiveCalls)
    }

    @Test fun aTamperedDownloadIsDetected() {
        val m = setup()
        net.bytes(storageUrl, apkBytes.copyOf().also { it[1234] = (it[1234] + 1).toByte() })
        assertEquals(PrepareFailure.ChecksumMismatch, failed(prepare(m)).failure)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun anUnusableChecksumFileStopsBeforeDownloadingTheApk() {
        listOf("", "not a hash", "${"a".repeat(64)}  other.apk", "<html>${"a".repeat(64)}</html>").forEach { bad ->
            val m = setup(sum = bad)
            assertEquals("'$bad'", PrepareFailure.ChecksumUnavailable, failed(prepare(m)).failure)
            assertFalse(net.opened.any { it == apkUrl })
        }
    }

    @Test fun aMissingChecksumFileIsAFailureNotASkip() {
        val m = setup().also { net.status(sumUrl, 404) }
        assertEquals(PrepareFailure.Network, failed(prepare(m)).failure)
        assertFalse(net.opened.any { it == apkUrl })
    }

    @Test fun aTruncatedDownloadIsRejected() {
        val m = setup()
        net.bytes(storageUrl, apkBytes.copyOf(1000), declareLength = false)
        assertEquals(PrepareFailure.SizeMismatch, failed(prepare(m)).failure)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun aServerThatSendsMoreThanAdvertisedIsRejected() {
        val m = setup()
        net.bytes(storageUrl, apkBytes + ByteArray(10), declareLength = false)
        assertEquals(PrepareFailure.SizeMismatch, failed(prepare(m)).failure)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun aValidChecksumDoesNotBypassPackageChecks() {
        val m = setup()
        inspector.archive = inspector.archive!!.copy(signerSha256 = setOf("bb".repeat(32)))
        val f = failed(prepare(m))
        assertEquals(PrepareFailure.PackageRejected, f.failure)
        assertEquals(PackageRejection.SignerMismatch, f.rejection)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun otherPackageRejectionsAreReportedAndCleanedUp() {
        val cases = mapOf(
            PackageRejection.WrongPackage to { f: PackageFacts -> f.copy(packageName = "evil.app") },
            PackageRejection.VersionMismatch to { f: PackageFacts -> f.copy(versionName = "1.2.0") },
            PackageRejection.VersionCodeNotNewer to { f: PackageFacts -> f.copy(versionCode = 1) },
            PackageRejection.NoSigner to { f: PackageFacts -> f.copy(signerSha256 = emptySet()) },
        )
        cases.forEach { (reason, mutate) ->
            val m = setup()
            inspector.archive = mutate(inspector.archive!!)
            assertEquals(reason, failed(prepare(m)).rejection)
            assertEquals(emptyList<String>(), leftovers())
        }
    }

    @Test fun anUnreadableApkOrInstalledAppIsRejected() {
        val a = setup().also { inspector.archive = null }
        assertEquals(PrepareFailure.PackageUnreadable, failed(prepare(a)).failure)
        assertEquals(emptyList<String>(), leftovers())
        val b = setup().also { inspector.installed = null }
        assertEquals(PrepareFailure.PackageUnreadable, failed(prepare(b)).failure)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun notEnoughStorageFailsBeforeAnyDownload() {
        val m = setup(freeSpace = 1_000)
        assertEquals(PrepareFailure.InsufficientStorage, failed(prepare(m)).failure)
        assertTrue(net.opened.none { it == sumUrl || it == apkUrl })
    }

    @Test fun staleFilesAreRemovedBeforeEachDownload() {
        val m = setup()
        val r = release(m)
        work.mkdirs()
        File(work, "old.apk").writeText("stale"); File(work, "moon-0.9.0.apk.part").writeText("stale")
        prepare(m, r)
        assertEquals(listOf("moon-1.1.0.apk"), leftovers())
    }

    @Test fun networkFailureMidDownloadLeavesNothingBehind() {
        val m = setup()
        net.route(storageUrl) { FakeConnection(it, 200, mapOf("Content-Length" to apkBytes.size.toString()), apkBytes, failBody = true) }
        assertEquals(PrepareFailure.Network, failed(prepare(m)).failure)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun aRedirectToAnUntrustedHostIsBlockedAndCleanedUp() {
        val m = setup()
        net.redirect(apkUrl, "https://evil.example/moon.apk")
        assertEquals(PrepareFailure.Blocked, failed(prepare(m)).failure)
        assertFalse(net.opened.contains("https://evil.example/moon.apk"))
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun cancellationLeavesNothingBehind() {
        val m = setup()
        val r = release(m)
        runBlocking {
            lateinit var job: Job
            job = launch(Dispatchers.Default) { m.prepare(r) { job.cancel() } }
            job.join()
            assertTrue(job.isCancelled)
        }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun discardRemovesAStagedUpdate() {
        val m = setup()
        val ready = prepare(m) as PrepareOutcome.Ready
        assertTrue(ready.update.file.isFile)
        m.discard()
        assertFalse(ready.update.file.exists())
        assertNull(work.listFiles()?.firstOrNull())
    }
}
