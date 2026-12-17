package dev.kamidanji.moon.core.updater

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.coroutines.coroutineContext

/** Opens a connection to [url]. Replaceable in tests; production uses the platform's HTTPS stack. */
fun interface ConnectionFactory {
    fun open(url: URL): HttpURLConnection
}

enum class FetchErrorKind { BlockedUrl, TooManyRedirects, NotFound, RateLimited, HttpError, TooLarge, SizeMismatch, Network }

data class FetchError(val kind: FetchErrorKind, val httpStatus: Int? = null)

sealed interface FetchResult<out T> {
    data class Success<T>(val value: T) : FetchResult<T>
    data class Failure(val error: FetchError) : FetchResult<Nothing>
}

/**
 * The only code in Moon that talks to the network. It is deliberately small and strict:
 *  - every URL, including every redirect target, must be `https`, on the default port, without credentials, and
 *    on an exact-match host allow-list (no wildcards, no suffix matching);
 *  - redirects are followed manually (at most [maxRedirects]) so each hop is validated;
 *  - no cookies, no authentication, no custom identifiers: only a fixed generic User-Agent;
 *  - responses are size-capped by header *and* by counting the bytes actually read;
 *  - compression is refused (`Accept-Encoding: identity`) so sizes can be verified exactly.
 * Failures are reported as values without any response content or URL, so nothing sensitive can leak into logs.
 */
class UpdateHttpClient(
    private val factory: ConnectionFactory = ConnectionFactory { it.openConnection() as HttpURLConnection },
    private val allowedHosts: Set<String> = DEFAULT_ALLOWED_HOSTS,
    private val maxRedirects: Int = 5,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
) {
    /** GET [url] and return the body as UTF-8 text, refusing more than [maxBytes]. */
    suspend fun getText(url: String, accept: String, maxBytes: Int): FetchResult<String> =
        execute(url, accept, maxBytes.toLong(), expectedSize = null) { input ->
            val buffer = ByteArray(8 * 1024)
            val out = java.io.ByteArrayOutputStream()
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            out.toString(Charsets.UTF_8)
        }

    /**
     * GET [url] into [sink]. The body must be exactly [expectedSize] bytes: a different Content-Length, more bytes
     * than that, or fewer bytes than that is a failure. [onProgress] receives the running byte count.
     */
    suspend fun download(url: String, sink: OutputStream, expectedSize: Long, onProgress: (Long) -> Unit): FetchResult<Long> {
        val result = execute(url, "application/octet-stream", expectedSize, expectedSize) { input ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                sink.write(buffer, 0, n)
                total += n
                onProgress(total)
            }
            total
        }
        if (result is FetchResult.Success && result.value != expectedSize) {
            return FetchResult.Failure(FetchError(FetchErrorKind.SizeMismatch))
        }
        return result
    }

    private class TooLargeException : IOException()

    private class LimitedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) add(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) add(it.toLong()) }
        private fun add(n: Long) {
            count += n
            if (count > limit) throw TooLargeException()
        }
    }

    private suspend fun <T> execute(
        startUrl: String,
        accept: String,
        maxBytes: Long,
        expectedSize: Long?,
        consume: suspend (InputStream) -> T,
    ): FetchResult<T> = withContext(Dispatchers.IO) {
        var current = startUrl
        for (hop in 0..maxRedirects) {
            val url = validate(current) ?: return@withContext fail(FetchErrorKind.BlockedUrl)
            val connection = try {
                factory.open(url)
            } catch (e: IOException) {
                return@withContext fail(FetchErrorKind.Network)
            }
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept", accept)
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (url.host == "api.github.com") connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")

                val code = connection.responseCode
                when {
                    code in REDIRECT_CODES -> {
                        val location = connection.getHeaderField("Location")
                            ?: return@withContext FetchResult.Failure(FetchError(FetchErrorKind.HttpError, code))
                        if (location.isBlank()) return@withContext fail(FetchErrorKind.BlockedUrl)
                        current = try {
                            URI(current).resolve(location).toString()
                        } catch (e: Exception) {
                            return@withContext fail(FetchErrorKind.BlockedUrl)
                        }
                    }
                    code == HttpURLConnection.HTTP_OK -> {
                        val declared = connection.contentLengthLong
                        if (declared > maxBytes) return@withContext fail(FetchErrorKind.TooLarge)
                        if (expectedSize != null && declared != -1L && declared != expectedSize) {
                            return@withContext fail(FetchErrorKind.SizeMismatch)
                        }
                        return@withContext FetchResult.Success(
                            LimitedInputStream(connection.inputStream, maxBytes).use { consume(it) },
                        )
                    }
                    code == HttpURLConnection.HTTP_NOT_FOUND -> return@withContext fail(FetchErrorKind.NotFound, code)
                    code == 429 || (code == HttpURLConnection.HTTP_FORBIDDEN && connection.getHeaderField("X-RateLimit-Remaining") == "0") ->
                        return@withContext fail(FetchErrorKind.RateLimited, code)
                    else -> return@withContext fail(FetchErrorKind.HttpError, code)
                }
            } catch (e: TooLargeException) {
                return@withContext fail(FetchErrorKind.TooLarge)
            } catch (e: IOException) {
                return@withContext fail(FetchErrorKind.Network)
            } finally {
                connection.disconnect()
            }
        }
        fail(FetchErrorKind.TooManyRedirects)
    }

    private fun fail(kind: FetchErrorKind, status: Int? = null) = FetchResult.Failure(FetchError(kind, status))

    /** Returns the parsed URL only if it satisfies every rule above. */
    private fun validate(text: String): URL? {
        val uri = try { URI(text) } catch (e: Exception) { return null }
        if (uri.scheme != "https") return null
        if (uri.rawUserInfo != null || uri.rawFragment != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        val host = uri.host ?: return null
        if (host !in allowedHosts) return null
        return try { uri.toURL() } catch (e: Exception) { null }
    }

    companion object {
        const val USER_AGENT = "Moon-Updater"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        /** Exact hosts GitHub uses for the release API, release pages and release-asset storage. */
        val DEFAULT_ALLOWED_HOSTS = setOf(
            "api.github.com",
            "github.com",
            "release-assets.githubusercontent.com",
            "objects.githubusercontent.com",
        )
    }
}
