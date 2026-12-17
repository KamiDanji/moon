package dev.kamidanji.moon.core.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    private val source = UpdateSource.Moon

    private fun body(tag: String, draft: Boolean = false, prerelease: Boolean = false): String {
        val v = tag.removePrefix("v")
        fun a(n: String) = """{"name":"$n","size":100,"browser_download_url":"${source.downloadUrl(tag, n)}"}"""
        return """{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"body":"n","assets":[${a("moon-$v.apk")},${a("moon-$v.apk.sha256")}]}"""
    }

    private fun status(installed: String, body: String) = UpdateChecker.evaluate(installed, body, source)

    @Test fun newerReleaseIsAvailable() {
        val s = status("0.1.0", body("v0.2.0"))
        assertEquals(AppVersion(0, 2, 0), (s as UpdateStatus.Available).release.version)
    }

    @Test fun sameOrOlderReleaseIsUpToDate() {
        assertEquals(UpdateStatus.UpToDate, status("1.0.0", body("v1.0.0")))
        assertEquals(UpdateStatus.UpToDate, status("1.0.0", body("v0.9.9")))
    }

    @Test fun comparisonIsNumeric() {
        assertTrue(status("1.9.0", body("v1.10.0")) is UpdateStatus.Available)
        assertEquals(UpdateStatus.UpToDate, status("1.10.0", body("v1.9.0")))
    }

    @Test fun draftsAndPrereleasesAreNeverOffered() {
        assertEquals(UpdateStatus.UpToDate, status("0.1.0", body("v9.0.0", draft = true)))
        assertEquals(UpdateStatus.UpToDate, status("0.1.0", body("v9.0.0", prerelease = true)))
    }

    @Test fun anUnreadableInstalledVersionBlocksTheCheck() {
        assertEquals(UpdateStatus.InstalledVersionUnreadable, status("dev-build", body("v2.0.0")))
    }

    @Test fun invalidReleasesAreReportedNotOffered() {
        assertEquals(UpdateStatus.InvalidRelease(InvalidReleaseReason.MalformedJson), status("0.1.0", "<html>"))
        assertEquals(UpdateStatus.InvalidRelease(InvalidReleaseReason.BadTag), status("0.1.0", body("v1.0.0").replace("\"v1.0.0\"", "\"latest\"")))
    }
}
