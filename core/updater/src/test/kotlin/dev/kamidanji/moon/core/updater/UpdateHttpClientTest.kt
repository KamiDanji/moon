package dev.kamidanji.moon.core.updater

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class UpdateHttpClientTest {
    private val api = "https://api.github.com/repos/KamiDanji/moon/releases/latest"
    private val asset = "https://github.com/KamiDanji/moon/releases/download/v1.0.0/moon-1.0.0.apk"
    private val storage = "https://release-assets.githubusercontent.com/github-production-release-asset/1/abc?sig=x"

    private fun error(r: FetchResult<*>) = (r as FetchResult.Failure).error
    private fun text(net: FakeNetwork, url: String = api, max: Int = 1000) = runBlocking { net.client().getText(url, "application/json", max) }

    @Test fun fetchesTextWithOnlyGenericHeaders() {
        val net = FakeNetwork().apply { text(api, "{\"ok\":true}") }
        assertEquals("{\"ok\":true}", (text(net) as FetchResult.Success).value)
        val c = net.connections.single()
        assertEquals("Moon-Updater", c.sentHeaders["User-Agent"])
        assertEquals("identity", c.sentHeaders["Accept-Encoding"])
        assertEquals("application/json", c.sentHeaders["Accept"])
        assertEquals("2022-11-28", c.sentHeaders["X-GitHub-Api-Version"])
        assertEquals(setOf("User-Agent", "Accept", "Accept-Encoding", "X-GitHub-Api-Version"), c.sentHeaders.keys)
        assertFalse(c.instanceFollowRedirects)
        assertFalse(c.useCaches)
        assertTrue(c.disconnected)
    }

    @Test fun followsAnAllowedRedirectAndValidatesEachHop() {
        val net = FakeNetwork().apply { redirect(asset, storage); bytes(storage, ByteArray(10)) }
        val sink = ByteArrayOutputStream()
        val r = runBlocking { net.client().download(asset, sink, 10) {} }
        assertEquals(10L, (r as FetchResult.Success).value)
        assertEquals(listOf(asset, storage), net.opened)
        assertTrue(net.connections.all { it.disconnected })
    }

    @Test fun resolvesRelativeRedirects() {
        val net = FakeNetwork().apply { redirect(api, "/repos/KamiDanji/moon/releases/9", 301); text("https://api.github.com/repos/KamiDanji/moon/releases/9", "x") }
        assertEquals("x", (text(net) as FetchResult.Success).value)
    }

    @Test fun neverContactsAHostOutsideTheAllowList() {
        listOf(
            "https://evil.example/x",
            "http://github.com/x",
            "https://github.com.evil.example/x",
            "https://evilgithub.com/x",
            "https://notapi.github.com/x",
            "https://release-assets.githubusercontent.com.evil.io/x",
            "https://github.com@evil.example/x",
            "https://user:pw@github.com/x",
            "https://github.com:8443/x",
            "https://github.com/x#frag",
            "ftp://github.com/x",
            "file:///etc/passwd",
            "//evil.example/x",
            "not a url",
            "",
        ).forEach { target ->
            val viaRedirect = FakeNetwork().apply { redirect(api, target) }
            assertEquals("redirect to '$target'", FetchErrorKind.BlockedUrl, error(text(viaRedirect)).kind)
            assertEquals("redirect target must never be opened", listOf(api), viaRedirect.opened)
            val direct = FakeNetwork()
            assertEquals("direct '$target'", FetchErrorKind.BlockedUrl, error(text(direct, url = target)).kind)
            assertTrue(direct.opened.isEmpty())
        }
    }

    @Test fun stopsAfterTooManyRedirects() {
        val net = FakeNetwork().apply { redirect(api, api) }
        assertEquals(FetchErrorKind.TooManyRedirects, error(runBlocking { net.client(maxRedirects = 5).getText(api, "a", 100) }).kind)
        assertEquals(6, net.opened.size)
    }

    @Test fun mapsHttpStatuses() {
        fun kind(code: Int, headers: Map<String, String> = emptyMap()) = error(text(FakeNetwork().apply { status(api, code, headers) }))
        assertEquals(FetchErrorKind.NotFound, kind(404).kind)
        assertEquals(FetchErrorKind.RateLimited, kind(429).kind)
        assertEquals(FetchErrorKind.RateLimited, kind(403, mapOf("X-RateLimit-Remaining" to "0")).kind)
        assertEquals(FetchError(FetchErrorKind.HttpError, 403), kind(403))
        assertEquals(FetchError(FetchErrorKind.HttpError, 500), kind(500))
        assertEquals(FetchError(FetchErrorKind.HttpError, 304), kind(304))
        assertEquals(FetchError(FetchErrorKind.HttpError, 302), kind(302)) // redirect without Location
    }

    @Test fun networkFailuresAreReportedAsValues() {
        assertEquals(FetchErrorKind.Network, error(text(FakeNetwork().apply { fail(api) })).kind)
        assertEquals(FetchErrorKind.Network, error(text(FakeNetwork().apply { fail(api, javax.net.ssl.SSLHandshakeException("bad cert")) })).kind)
    }

    @Test fun textResponsesAreCappedByHeaderAndByActualBytes() {
        val declared = FakeNetwork().apply { text(api, "x".repeat(50)) }
        assertEquals(FetchErrorKind.TooLarge, error(text(declared, max = 10)).kind)
        val undeclared = FakeNetwork().apply { bytes(api, ByteArray(50), declareLength = false) }
        assertEquals(FetchErrorKind.TooLarge, error(text(undeclared, max = 10)).kind)
        assertEquals("x".repeat(10), (text(FakeNetwork().apply { text(api, "x".repeat(10)) }, max = 10) as FetchResult.Success).value)
    }

    @Test fun downloadMustBeExactlyTheExpectedSize() {
        fun run(net: FakeNetwork, expected: Long): FetchResult<Long> = runBlocking { net.client().download(asset, ByteArrayOutputStream(), expected) {} }
        assertEquals(FetchErrorKind.SizeMismatch, error(run(FakeNetwork().apply { bytes(asset, ByteArray(10)) }, 20)).kind) // header says 10
        assertEquals(FetchErrorKind.SizeMismatch, error(run(FakeNetwork().apply { bytes(asset, ByteArray(10), declareLength = false) }, 20)).kind) // short body
        assertEquals(FetchErrorKind.TooLarge, error(run(FakeNetwork().apply { bytes(asset, ByteArray(30), declareLength = false) }, 20)).kind) // long body
        assertEquals(FetchErrorKind.TooLarge, error(run(FakeNetwork().apply { bytes(asset, ByteArray(30)) }, 20)).kind) // header larger than cap
        assertEquals(20L, (run(FakeNetwork().apply { bytes(asset, ByteArray(20), declareLength = false) }, 20) as FetchResult.Success).value)
    }

    @Test fun aWrongDeclaredLengthAbortsBeforeAnyByteIsWritten() {
        val sink = ByteArrayOutputStream()
        val net = FakeNetwork().apply { bytes(asset, ByteArray(10)) }
        assertEquals(FetchErrorKind.SizeMismatch, error(runBlocking { net.client().download(asset, sink, 20) {} }).kind)
        assertEquals(0, sink.size())
    }

    @Test fun reportsMonotonicProgress() {
        val net = FakeNetwork().apply { bytes(asset, ByteArray(200_000)) }
        val seen = mutableListOf<Long>()
        runBlocking { net.client().download(asset, ByteArrayOutputStream(), 200_000) { seen += it } }
        assertTrue(seen.size > 1)
        assertEquals(seen.sorted(), seen)
        assertEquals(200_000L, seen.last())
    }

    @Test fun cancellationStopsTheTransferAndClosesTheConnection() {
        val net = FakeNetwork().apply { bytes(asset, ByteArray(500_000)) }
        val sink = ByteArrayOutputStream()
        runBlocking {
            lateinit var job: Job
            job = launch(Dispatchers.Default) { net.client().download(asset, sink, 500_000) { job.cancel() } }
            job.join()
            assertTrue(job.isCancelled)
        }
        assertTrue(sink.size() < 500_000)
        assertTrue(net.connections.single().disconnected)
    }

    @Test fun ioFailureWhileReadingBodyIsANetworkError() {
        val net = FakeNetwork().apply { route(asset) { FakeConnection(it, 200, mapOf("Content-Length" to "10"), ByteArray(10), failBody = true) } }
        assertEquals(FetchErrorKind.Network, error(runBlocking { net.client().download(asset, ByteArrayOutputStream(), 10) {} }).kind)
    }
}
