package dev.kamidanji.moon.core.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseParserTest {
    private val source = UpdateSource.Moon

    private fun asset(name: String, size: Long = 1000, url: String? = null, tag: String = "v1.2.0") =
        """{"name":"$name","size":$size,"browser_download_url":"${url ?: source.downloadUrl(tag, name)}"}"""

    private fun release(
        tag: String = "v1.2.0",
        draft: Boolean = false,
        prerelease: Boolean = false,
        body: String = "Notes",
        assets: List<String> = listOf(asset("moon-1.2.0.apk", 5_000_000), asset("moon-1.2.0.apk.sha256", 90)),
    ) = """{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"body":"$body","assets":[${assets.joinToString(",")}],"extra":{"x":1}}"""

    private fun parse(json: String) = ReleaseParser.parse(json, source)
    private fun invalid(json: String) = (parse(json) as ReleaseParseResult.Invalid).reason

    @Test fun acceptsAWellFormedRelease() {
        val r = (parse(release()) as ReleaseParseResult.Valid).release
        assertEquals("v1.2.0", r.tag)
        assertEquals(AppVersion(1, 2, 0), r.version)
        assertEquals("Notes", r.notes)
        assertEquals("moon-1.2.0.apk", r.apk.name)
        assertEquals(5_000_000L, r.apk.sizeBytes)
        assertEquals("https://github.com/KamiDanji/moon/releases/download/v1.2.0/moon-1.2.0.apk.sha256", r.checksum.url)
    }

    @Test fun draftsAndPrereleasesAreSkippedNotOffered() {
        assertEquals(ReleaseParseResult.Skipped(SkippedReleaseReason.Draft), parse(release(draft = true)))
        assertEquals(ReleaseParseResult.Skipped(SkippedReleaseReason.Prerelease), parse(release(prerelease = true)))
    }

    @Test fun malformedOrNonObjectJsonIsInvalid() {
        listOf("", "not json", "[]", "null", "{", """{"tag_name":5}""", """{"tag_name":"v1.0.0","assets":"x"}""")
            .forEach { assertEquals("'$it'", InvalidReleaseReason.MalformedJson, invalid(it)) }
    }

    @Test fun oversizedResponseIsRejectedBeforeParsing() {
        val big = release(body = "a".repeat(ReleaseInfo.MAX_RESPONSE_CHARS))
        assertEquals(InvalidReleaseReason.ResponseTooLarge, invalid(big))
    }

    @Test fun badTagsAreRejected() {
        listOf("1.2.0", "v1.2", "v1.2.0-rc1", "latest", "v01.2.0", "V1.2.0").forEach {
            assertEquals("'$it'", InvalidReleaseReason.BadTag, invalid(release(tag = it)))
        }
        assertEquals(InvalidReleaseReason.BadTag, invalid("""{"assets":[]}"""))
    }

    @Test fun missingAssetsAreInvalid() {
        assertEquals(InvalidReleaseReason.MissingApk, invalid(release(assets = listOf(asset("moon-1.2.0.apk.sha256", 90)))))
        assertEquals(InvalidReleaseReason.MissingChecksum, invalid(release(assets = listOf(asset("moon-1.2.0.apk")))))
        assertEquals(InvalidReleaseReason.MissingApk, invalid(release(assets = emptyList())))
    }

    @Test fun assetsForAnotherVersionAreNotAccepted() {
        val other = listOf(asset("moon-1.1.0.apk", tag = "v1.2.0"), asset("moon-1.1.0.apk.sha256", tag = "v1.2.0"))
        assertEquals(InvalidReleaseReason.MissingApk, invalid(release(assets = other)))
        assertEquals(InvalidReleaseReason.MissingApk, invalid(release(assets = listOf(asset("other.apk"), asset("moon-1.2.0.apk.sha256")))))
    }

    @Test fun duplicateAssetsAreRejected() {
        val dup = listOf(asset("moon-1.2.0.apk"), asset("moon-1.2.0.apk"), asset("moon-1.2.0.apk.sha256"))
        assertEquals(InvalidReleaseReason.DuplicateAsset, invalid(release(assets = dup)))
    }

    @Test fun downloadUrlsMustBeExactlyTheOnesWeWouldBuild() {
        val name = "moon-1.2.0.apk"
        listOf(
            "http://github.com/KamiDanji/moon/releases/download/v1.2.0/$name",
            "https://evil.example/KamiDanji/moon/releases/download/v1.2.0/$name",
            "https://github.com/Other/moon/releases/download/v1.2.0/$name",
            "https://github.com/KamiDanji/other/releases/download/v1.2.0/$name",
            "https://github.com/KamiDanji/moon/releases/download/v9.9.9/$name",
            "https://github.com/KamiDanji/moon/releases/download/v1.2.0/$name?x=1",
            "https://github.com/KamiDanji/moon/releases/download/v1.2.0/../v1.2.0/$name",
            "https://github.com.evil.example/KamiDanji/moon/releases/download/v1.2.0/$name",
            "",
        ).forEach { url ->
            val assets = listOf(asset(name, url = url), asset("moon-1.2.0.apk.sha256"))
            assertEquals("'$url'", InvalidReleaseReason.BadAssetUrl, invalid(release(assets = assets)))
        }
        val badChecksumUrl = listOf(asset(name), asset("moon-1.2.0.apk.sha256", url = "https://evil.example/x"))
        assertEquals(InvalidReleaseReason.BadAssetUrl, invalid(release(assets = badChecksumUrl)))
    }

    @Test fun missingUrlIsInvalid() {
        val noUrl = """{"name":"moon-1.2.0.apk","size":10}"""
        assertEquals(InvalidReleaseReason.BadAssetUrl, invalid(release(assets = listOf(noUrl, asset("moon-1.2.0.apk.sha256")))))
    }

    @Test fun assetSizesAreBounded() {
        fun sized(apk: Long, sum: Long) = release(assets = listOf(asset("moon-1.2.0.apk", apk), asset("moon-1.2.0.apk.sha256", sum)))
        assertEquals(InvalidReleaseReason.BadAssetSize, invalid(sized(0, 90)))
        assertEquals(InvalidReleaseReason.BadAssetSize, invalid(sized(-5, 90)))
        assertEquals(InvalidReleaseReason.BadAssetSize, invalid(sized(ReleaseInfo.MAX_APK_BYTES + 1, 90)))
        assertEquals(InvalidReleaseReason.BadAssetSize, invalid(sized(1000, 0)))
        assertEquals(InvalidReleaseReason.BadAssetSize, invalid(sized(1000, ReleaseInfo.MAX_CHECKSUM_BYTES + 1)))
        assertTrue(parse(sized(ReleaseInfo.MAX_APK_BYTES, ReleaseInfo.MAX_CHECKSUM_BYTES)) is ReleaseParseResult.Valid)
    }

    @Test fun notesAreSanitisedAndCapped() {
        assertEquals("a\nb\tc", ReleaseParser.sanitizeNotes("a\r\nb\tc\u0000\u0007"))
        assertEquals("", ReleaseParser.sanitizeNotes("\u0000\u001b "))
        val capped = ReleaseParser.sanitizeNotes("x".repeat(10_000))
        assertEquals(ReleaseInfo.MAX_NOTES_CHARS, capped.length)
        assertTrue(capped.endsWith("…"))
        assertEquals("", (parse(release().replace("\"body\":\"Notes\",", "")) as ReleaseParseResult.Valid).release.notes)
        assertEquals("", (parse(release().replace("\"body\":\"Notes\"", "\"body\":null")) as ReleaseParseResult.Valid).release.notes)
    }
}
