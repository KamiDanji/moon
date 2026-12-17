package dev.kamidanji.moon.core.updater

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** A scripted HTTP connection: no sockets involved. */
class FakeConnection(
    url: URL,
    private val code: Int = 200,
    private val headers: Map<String, String> = emptyMap(),
    private val body: ByteArray = ByteArray(0),
    private val failWith: IOException? = null,
    private val failBody: Boolean = false,
) : HttpURLConnection(url) {
    var disconnected = false
    val sentHeaders = mutableMapOf<String, String>()

    override fun disconnect() { disconnected = true }
    override fun usingProxy() = false
    override fun connect() {}
    override fun getResponseCode(): Int { failWith?.let { throw it }; return code }
    override fun getHeaderField(name: String?): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    override fun getContentLengthLong(): Long = getHeaderField("Content-Length")?.toLong() ?: -1
    override fun getInputStream(): InputStream =
        if (failBody) object : InputStream() { override fun read(): Int = throw IOException("connection reset") } else ByteArrayInputStream(body)
    override fun setRequestProperty(key: String, value: String) { sentHeaders[key] = value }
}

/** Maps exact URL strings to connections and records every URL that was opened. */
class FakeNetwork {
    private val routes = mutableMapOf<String, (URL) -> FakeConnection>()
    val opened = mutableListOf<String>()
    val connections = mutableListOf<FakeConnection>()

    fun route(url: String, make: (URL) -> FakeConnection) { routes[url] = make }
    fun text(url: String, text: String, extraHeaders: Map<String, String> = emptyMap()) = bytes(url, text.toByteArray(), extraHeaders)
    fun bytes(url: String, body: ByteArray, extraHeaders: Map<String, String> = emptyMap(), declareLength: Boolean = true) =
        route(url) { FakeConnection(it, 200, (if (declareLength) mapOf("Content-Length" to body.size.toString()) else emptyMap()) + extraHeaders, body) }
    fun status(url: String, code: Int, headers: Map<String, String> = emptyMap()) = route(url) { FakeConnection(it, code, headers) }
    fun redirect(url: String, to: String, code: Int = 302) = status(url, code, mapOf("Location" to to))
    fun fail(url: String, e: IOException = IOException("down")) = route(url) { FakeConnection(it, failWith = e) }

    val factory = ConnectionFactory { url ->
        opened += url.toString()
        val make = routes[url.toString()] ?: error("unexpected request to $url")
        make(url).also { connections += it }
    }
    fun client(maxRedirects: Int = 5) = UpdateHttpClient(factory, maxRedirects = maxRedirects)
}
