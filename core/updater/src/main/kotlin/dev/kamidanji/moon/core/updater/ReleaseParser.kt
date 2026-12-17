package dev.kamidanji.moon.core.updater

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Parses the GitHub "latest release" response. The response is untrusted input: everything the app later
 * downloads is derived from the *tag*, never from free-form URLs in the payload. An asset is accepted only if its
 * name is exactly the expected one and its download URL is exactly the URL we would build ourselves.
 */
object ReleaseParser {
    @Serializable
    private data class Dto(
        @SerialName("tag_name") val tag: String? = null,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val body: String? = null,
        val assets: List<AssetDto> = emptyList(),
    )

    @Serializable
    private data class AssetDto(
        val name: String? = null,
        val size: Long = -1,
        @SerialName("browser_download_url") val url: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = false; coerceInputValues = false }

    fun parse(responseBody: String, source: UpdateSource): ReleaseParseResult {
        if (responseBody.length > ReleaseInfo.MAX_RESPONSE_CHARS) return invalid(InvalidReleaseReason.ResponseTooLarge)
        val dto = try {
            json.decodeFromString(Dto.serializer(), responseBody)
        } catch (e: Exception) { // serialization and illegal-argument errors alike mean "not a release we understand"
            return invalid(InvalidReleaseReason.MalformedJson)
        }
        if (dto.draft) return ReleaseParseResult.Skipped(SkippedReleaseReason.Draft)
        if (dto.prerelease) return ReleaseParseResult.Skipped(SkippedReleaseReason.Prerelease)

        val tag = dto.tag ?: return invalid(InvalidReleaseReason.BadTag)
        val version = AppVersion.parse(tag) ?: return invalid(InvalidReleaseReason.BadTag)
        // The tag must be the canonical spelling (`v1.2.3`), so the URL built from it is unambiguous.
        if (tag != "v$version") return invalid(InvalidReleaseReason.BadTag)

        val apkName = ReleaseInfo.apkName(version)
        val checksumName = ReleaseInfo.checksumName(version)
        val apkCandidates = dto.assets.filter { it.name == apkName }
        val checksumCandidates = dto.assets.filter { it.name == checksumName }
        if (apkCandidates.size > 1 || checksumCandidates.size > 1) return invalid(InvalidReleaseReason.DuplicateAsset)
        val apkDto = apkCandidates.singleOrNull() ?: return invalid(InvalidReleaseReason.MissingApk)
        val checksumDto = checksumCandidates.singleOrNull() ?: return invalid(InvalidReleaseReason.MissingChecksum)

        if (apkDto.url != source.downloadUrl(tag, apkName) || checksumDto.url != source.downloadUrl(tag, checksumName)) {
            return invalid(InvalidReleaseReason.BadAssetUrl)
        }
        if (apkDto.size !in 1..ReleaseInfo.MAX_APK_BYTES || checksumDto.size !in 1..ReleaseInfo.MAX_CHECKSUM_BYTES) {
            return invalid(InvalidReleaseReason.BadAssetSize)
        }

        return ReleaseParseResult.Valid(
            ReleaseInfo(
                tag = tag,
                version = version,
                notes = sanitizeNotes(dto.body.orEmpty()),
                apk = ReleaseAsset(apkName, apkDto.url, apkDto.size),
                checksum = ReleaseAsset(checksumName, checksumDto.url, checksumDto.size),
            ),
        )
    }

    /** Keeps printable text, newlines and tabs; drops everything else; caps the length. */
    internal fun sanitizeNotes(raw: String): String {
        val cleaned = raw.replace("\r\n", "\n").filter { it == '\n' || it == '\t' || !it.isISOControl() }.trim()
        return if (cleaned.length <= ReleaseInfo.MAX_NOTES_CHARS) cleaned else cleaned.take(ReleaseInfo.MAX_NOTES_CHARS - 1).trimEnd() + "…"
    }

    private fun invalid(reason: InvalidReleaseReason) = ReleaseParseResult.Invalid(reason)
}
