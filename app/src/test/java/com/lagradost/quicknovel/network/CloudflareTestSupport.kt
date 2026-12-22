package com.lagradost.quicknovel.network

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

internal val testJson = jacksonObjectMapper()

internal fun testUrl(host: String, path: String = "/"): HttpUrl =
    HttpUrl.Builder().scheme("http").host(host).encodedPath(path).build()

internal fun localUrl(port: Int, path: String = "/"): HttpUrl =
    HttpUrl.Builder().scheme("http").host("127.0.0.1").port(port).encodedPath(path).build()

internal fun requestFor(url: HttpUrl = testUrl("localhost", "/target")): Request =
    Request.Builder().url(url).build()

internal fun responseFor(
    request: Request,
    code: Int,
    body: String = "",
    serverHeader: String? = null,
): Response {
    val builder = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("status")
        .body(body.toResponseBody("text/html".toMediaType()))
    if (serverHeader != null) builder.header("Server", serverHeader)
    return builder.build()
}

internal class TestHttpHeaders {
    private val entriesByName = LinkedHashMap<String, HeaderValues>()

    @Synchronized
    fun set(name: String, value: String) {
        entriesByName[name.lowercase(Locale.ROOT)] = HeaderValues(name, mutableListOf(value))
    }

    @Synchronized
    fun add(name: String, value: String) {
        val key = name.lowercase(Locale.ROOT)
        val existing = entriesByName[key]
        if (existing == null) {
            entriesByName[key] = HeaderValues(name, mutableListOf(value))
        } else {
            existing.values.add(value)
        }
    }

    @Synchronized
    fun getFirst(name: String): String? =
        entriesByName[name.lowercase(Locale.ROOT)]?.values?.firstOrNull()

    @Synchronized
    internal fun snapshot(): List<Pair<String, String>> =
        entriesByName.values.flatMap { entry -> entry.values.map { entry.name to it } }

    private class HeaderValues(val name: String, val values: MutableList<String>)
}

internal class HttpExchange(
    val requestMethod: String,
    val requestURI: URI,
    val requestHeaders: TestHttpHeaders,
    val responseHeaders: TestHttpHeaders,
    private val requestBody: ByteArray,
    private val output: OutputStream,
) {
    private var responded = false

    internal val hasResponded: Boolean get() = responded

    internal fun requestBodyText(): String = requestBody.toString(Charsets.UTF_8)

    @Synchronized
    internal fun writeResponse(status: Int, body: ByteArray) {
        if (responded) return
        responded = true
        responseHeaders.set("Content-Length", body.size.toString())
        responseHeaders.set("Connection", "close")
        val head = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reasonPhrase(status)).append("\r\n")
            responseHeaders.snapshot().forEach { (name, value) ->
                append(name).append(": ").append(value).append("\r\n")
            }
            append("\r\n")
        }
        val out = BufferedOutputStream(output)
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun reasonPhrase(status: Int): String = when (status) {
        200 -> "OK"
        403 -> "Forbidden"
        404 -> "Not Found"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        else -> "Status"
    }
}

internal class LocalHttpServer(private val handler: (HttpExchange) -> Unit) : Closeable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val connectionExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "local-test-http").apply { isDaemon = true }
    }
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()

    @Volatile
    private var closed = false
    private val acceptThread = Thread({ acceptLoop() }, "local-test-http-accept").apply {
        isDaemon = true
    }

    init {
        acceptThread.start()
    }

    val port: Int get() = server.localPort

    fun url(path: String = "/"): HttpUrl = localUrl(port, path)

    val baseUrl: String get() = url().toString()

    private fun acceptLoop() {
        while (!closed) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                if (closed) return
                continue
            }
            activeSockets.add(socket)
            try {
                connectionExecutor.execute { handleConnection(socket) }
            } catch (_: RejectedExecutionException) {
                activeSockets.remove(socket)
                closeQuietly(socket)
            }
        }
    }

    private fun handleConnection(socket: Socket) {
        try {
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val requestLine = readLine(input) ?: return
            if (requestLine.isBlank()) return
            val parts = requestLine.split(' ', limit = 3)
            if (parts.size < 2) return
            val headers = TestHttpHeaders()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers.add(line.substring(0, colon).trim(), line.substring(colon + 1).trim())
                }
            }
            val body = readRequestBody(input, headers)
            val exchange = HttpExchange(
                requestMethod = parts[0],
                requestURI = parseRequestUri(parts[1]),
                requestHeaders = headers,
                responseHeaders = TestHttpHeaders(),
                requestBody = body,
                output = output,
            )
            try {
                handler(exchange)
            } catch (_: Exception) {
                if (!exchange.hasResponded) {
                    runCatching { exchange.writeResponse(500, ByteArray(0)) }
                }
            } finally {
                if (!exchange.hasResponded) {
                    runCatching { exchange.writeResponse(500, ByteArray(0)) }
                }
            }
        } catch (_: IOException) {
        } catch (_: InterruptedException) {
        } finally {
            activeSockets.remove(socket)
            closeQuietly(socket)
        }
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        activeSockets.forEach { closeQuietly(it) }
        activeSockets.clear()
        connectionExecutor.shutdownNow()
        acceptThread.interrupt()
        runCatching { acceptThread.join(2_000) }
        runCatching { connectionExecutor.awaitTermination(2, TimeUnit.SECONDS) }
    }

    private fun closeQuietly(socket: Socket) {
        runCatching { socket.close() }
    }
}

private fun readLine(input: InputStream): String? {
    val buffer = ByteArrayOutputStream()
    while (true) {
        val byte = input.read()
        if (byte == -1) {
            if (buffer.size() == 0) return null
            return buffer.toByteArray().toString(Charsets.ISO_8859_1).removeSuffix("\r")
        }
        if (byte == '\n'.code) break
        buffer.write(byte)
    }
    return buffer.toByteArray().toString(Charsets.ISO_8859_1).removeSuffix("\r")
}

private fun readRequestBody(input: InputStream, headers: TestHttpHeaders): ByteArray {
    val transferEncoding = headers.getFirst("Transfer-Encoding")?.lowercase(Locale.ROOT)
    if (transferEncoding?.contains("chunked") == true) return readChunkedBody(input)
    val length = headers.getFirst("Content-Length")?.trim()?.toIntOrNull() ?: return ByteArray(0)
    if (length <= 0) return ByteArray(0)
    val buffer = ByteArray(length)
    var offset = 0
    while (offset < length) {
        val read = input.read(buffer, offset, length - offset)
        if (read < 0) break
        offset += read
    }
    return if (offset == length) buffer else buffer.copyOf(offset)
}

private fun readChunkedBody(input: InputStream): ByteArray {
    val output = ByteArrayOutputStream()
    while (true) {
        val sizeLine = readLine(input) ?: break
        val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
        if (size == 0) {
            while (true) {
                val trailer = readLine(input) ?: break
                if (trailer.isEmpty()) break
            }
            break
        }
        val chunk = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(chunk, offset, size - offset)
            if (read < 0) break
            offset += read
        }
        if (offset > 0) output.write(chunk, 0, offset)
        readLine(input)
    }
    return output.toByteArray()
}

private fun parseRequestUri(target: String): URI = try {
    URI(target)
} catch (_: Exception) {
    runCatching { URI.create(target.substringBefore('?')) }.getOrElse { URI.create("/") }
}

internal fun HttpExchange.readBodyText(): String = requestBodyText()

internal fun HttpExchange.respond(status: Int, body: String, contentType: String = "text/html") {
    responseHeaders.set("Content-Type", contentType)
    writeResponse(status, body.toByteArray(Charsets.UTF_8))
}

internal fun HttpExchange.respondJson(status: Int, body: String) =
    respond(status, body, "application/json")

internal fun HttpExchange.respondWithoutBody(status: Int) {
    writeResponse(status, ByteArray(0))
}

internal fun flareResponseJson(
    message: String,
    userAgent: String = "FlareAgent/1.0",
    cookies: List<Map<String, Any?>> = emptyList(),
    status: Int = 200,
    responseBody: String? = null,
    url: String = "http://localhost/target",
): String {
    val solution = mutableMapOf<String, Any?>(
        "url" to url,
        "status" to status,
        "cookies" to cookies,
        "userAgent" to userAgent,
    )
    if (responseBody != null) solution["response"] = responseBody
    val payload = mapOf(
        "solution" to solution,
        "status" to "ok",
        "message" to message,
        "startTimestamp" to 1,
        "endTimestamp" to 2,
        "version" to "3.0.0",
    )
    return testJson.writeValueAsString(payload)
}

internal fun solutionCookie(
    name: String,
    value: String,
    domain: String,
    path: String? = "/",
    expires: Double? = null,
    secure: Boolean? = null,
    httpOnly: Boolean? = null,
): Map<String, Any?> {
    val cookie = mutableMapOf<String, Any?>("name" to name, "value" to value, "domain" to domain)
    if (path != null) cookie["path"] = path
    if (expires != null) cookie["expires"] = expires
    if (secure != null) cookie["secure"] = secure
    if (httpOnly != null) cookie["httpOnly"] = httpOnly
    return cookie
}

internal fun awaitThreadBlocked(thread: Thread, timeoutSeconds: Long = 5) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
    while (System.nanoTime() < deadline) {
        when (thread.state) {
            Thread.State.WAITING, Thread.State.TIMED_WAITING, Thread.State.TERMINATED -> return
            else -> Thread.yield()
        }
    }
}

internal class RecordingCookieStore(
    private val delegate: MemoryCloudflareCookieStore = MemoryCloudflareCookieStore(),
) : CloudflareCookieStore {
    val saved: CopyOnWriteArrayList<List<CloudflareCookie>> = CopyOnWriteArrayList()

    override fun getCookies(url: HttpUrl): Map<String, String> = delegate.getCookies(url)

    override fun saveCookies(cookies: List<CloudflareCookie>) {
        saved.add(cookies)
        delegate.saveCookies(cookies)
    }

    override fun clearCookiesForHost(url: HttpUrl) = delegate.clearCookiesForHost(url)
}

internal fun parseJson(body: String): JsonNode = testJson.readTree(body)
