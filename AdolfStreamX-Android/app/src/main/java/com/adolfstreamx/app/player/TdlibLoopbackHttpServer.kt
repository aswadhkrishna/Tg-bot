package com.adolfstreamx.app.player

import android.net.Uri
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Localhost-only HTTP/1.1 range bridge that exposes [TdlibStreamCoordinator] random-access
 * streaming to native LibVLC without downloading the entire Telegram file upfront.
 */
class TdlibLoopbackHttpServer(
    private val coordinator: TdlibStreamCoordinator,
) {
    private val lock = Any()
    private val tokenBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
    private val authToken: String = tokenBytes.joinToString("") { "%02x".format(it) }

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var workerExecutor: ExecutorService? = null
    private val running = AtomicBoolean(false)
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()

    private val activeConnectionsCount = AtomicInteger(0)
    private val totalRequestsCount = AtomicLong(0L)
    private val totalBytesServedCount = AtomicLong(0L)

    val port: Int
        get() = serverSocket?.localPort ?: -1

    val activeConnections: Int
        get() = activeConnectionsCount.get()

    val totalRequestsServed: Long
        get() = totalRequestsCount.get()

    val totalBytesServed: Long
        get() = totalBytesServedCount.get()

    fun ensureStarted(): Int {
        synchronized(lock) {
            serverSocket?.takeIf { running.get() && !it.isClosed }?.let { return it.localPort }

            val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val ss = ServerSocket(0, 32, loopback)
            serverSocket = ss
            running.set(true)

            val executor = Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "tdlib-loopback-worker").apply { isDaemon = true }
            }
            workerExecutor = executor

            val thread = Thread({
                while (running.get() && !ss.isClosed) {
                    try {
                        val client = ss.accept()
                        activeSockets.add(client)
                        executor.execute {
                            try {
                                handleClient(client)
                            } finally {
                                activeSockets.remove(client)
                                runCatching { client.close() }
                            }
                        }
                    } catch (_: IOException) {
                        if (!running.get() || ss.isClosed) break
                    }
                }
            }, "tdlib-loopback-accept").apply {
                isDaemon = true
                start()
            }
            acceptThread = thread
            return ss.localPort
        }
    }

    fun buildStreamUri(fileId: Int, totalSize: Long, mimeType: String): Uri {
        val boundPort = ensureStarted()
        val encodedMime = URLEncoder.encode(mimeType.ifBlank { "application/octet-stream" }, "UTF-8")
        return Uri.parse("http://127.0.0.1:$boundPort/stream/$authToken/$fileId?size=$totalSize&mime=$encodedMime")
    }

    fun stop() {
        synchronized(lock) {
            running.set(false)
            runCatching { serverSocket?.close() }
            serverSocket = null
            activeSockets.forEach { sock -> runCatching { sock.close() } }
            activeSockets.clear()
            acceptThread?.interrupt()
            acceptThread = null
            workerExecutor?.shutdownNow()
            workerExecutor = null
        }
    }

    private fun handleClient(socket: Socket) {
        activeConnectionsCount.incrementAndGet()
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())

            val request = readHttpRequest(input) ?: return
            totalRequestsCount.incrementAndGet()

            if (request.method != "GET" && request.method != "HEAD") {
                writeSimpleResponse(output, 405, "Method Not Allowed", "Method not allowed")
                return
            }

            val parsedTarget = parseTarget(request.target)
            if (parsedTarget == null) {
                writeSimpleResponse(output, 404, "Not Found", "Invalid stream target")
                return
            }

            if (!MessageDigest.isEqual(
                    parsedTarget.token.toByteArray(StandardCharsets.UTF_8),
                    authToken.toByteArray(StandardCharsets.UTF_8),
                )
            ) {
                writeSimpleResponse(output, 403, "Forbidden", "Forbidden")
                return
            }

            var totalSize = parsedTarget.sizeHint
            if (totalSize <= 0L) {
                val info = runBlocking { coordinator.getFileInfo(parsedTarget.fileId) }
                if (info != null) {
                    totalSize = maxOf(info.size, info.expectedSize)
                }
            }
            if (totalSize <= 0L) {
                writeSimpleResponse(output, 404, "Not Found", "Unknown file size")
                return
            }

            val rangeHeader = request.headers["range"]
            val byteRange = parseRangeHeader(rangeHeader, totalSize)
            if (byteRange == null) {
                val headers = buildString {
                    append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                    append("Content-Range: bytes */$totalSize\r\n")
                    append("Content-Length: 0\r\n")
                    append("Connection: close\r\n\r\n")
                }
                output.write(headers.toByteArray(StandardCharsets.US_ASCII))
                output.flush()
                return
            }

            val contentLength = (byteRange.end - byteRange.start) + 1L
            val statusLine = if (byteRange.isPartial) {
                "HTTP/1.1 206 Partial Content"
            } else {
                "HTTP/1.1 200 OK"
            }
            val headerBlock = buildString {
                append(statusLine).append("\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Type: ").append(parsedTarget.mimeType).append("\r\n")
                append("Content-Length: ").append(contentLength).append("\r\n")
                if (byteRange.isPartial) {
                    append("Content-Range: bytes ")
                        .append(byteRange.start)
                        .append('-')
                        .append(byteRange.end)
                        .append('/')
                        .append(totalSize)
                        .append("\r\n")
                }
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(headerBlock.toByteArray(StandardCharsets.US_ASCII))
            output.flush()

            if (request.method == "HEAD") {
                return
            }

            streamRange(
                socket = socket,
                output = output,
                fileId = parsedTarget.fileId,
                start = byteRange.start,
                endInclusive = byteRange.end,
                totalSize = totalSize,
            )
        } catch (_: IOException) {
            // Normal when LibVLC aborts/seeks and closes the loopback socket.
        } catch (_: InterruptedException) {
            if (running.get()) {
                Thread.currentThread().interrupt()
            }
        } finally {
            activeConnectionsCount.decrementAndGet()
        }
    }

    private fun streamRange(
        socket: Socket,
        output: BufferedOutputStream,
        fileId: Int,
        start: Long,
        endInclusive: Long,
        totalSize: Long,
    ) {
        coordinator.acquireReader(fileId)
        var raf: RandomAccessFile? = null
        var currentPath: String? = null
        try {
            var pos = start
            var remaining = (endInclusive - start) + 1L
            val buffer = ByteArray(STREAM_BUFFER_BYTES)

            while (remaining > 0L && running.get() && !socket.isClosed) {
                val available = runBlocking {
                    coordinator.waitForAvailableBytes(
                        fileId = fileId,
                        position = pos,
                        totalSize = totalSize,
                        requestedLength = remaining,
                    )
                }
                if (available <= 0L) {
                    break
                }

                coordinator.triggerPrefetchIfNeededAsync(
                    fileId = fileId,
                    currentPosition = pos,
                    availableAhead = available,
                    totalSize = totalSize,
                )

                val resolvedPath = coordinator.currentLocalPath(fileId)
                    ?: runBlocking { coordinator.getFileInfo(fileId)?.local?.path?.takeIf { it.isNotBlank() } }
                    ?: break

                if (raf == null || resolvedPath != currentPath) {
                    runCatching { raf?.close() }
                    raf = RandomAccessFile(resolvedPath, "r")
                    currentPath = resolvedPath
                }

                val toRead = min(buffer.size.toLong(), min(available, remaining)).toInt()
                raf.seek(pos)
                var bytesRead = raf.read(buffer, 0, toRead)
                if (bytesRead <= 0) {
                    runCatching { raf.close() }
                    raf = RandomAccessFile(resolvedPath, "r")
                    raf.seek(pos)
                    bytesRead = raf.read(buffer, 0, toRead)
                    if (bytesRead <= 0) break
                }

                totalBytesServedCount.addAndGet(bytesRead.toLong())
                try {
                    output.write(buffer, 0, bytesRead)
                    output.flush()
                } catch (e: IOException) {
                    totalBytesServedCount.addAndGet(-bytesRead.toLong())
                    throw e
                }

                coordinator.recordBytesRead(fileId, bytesRead)
                pos += bytesRead
                remaining -= bytesRead
            }
        } finally {
            runCatching { raf?.close() }
            coordinator.releaseReader(fileId)
        }
    }

    private data class HttpRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
    )

    private data class ParsedTarget(
        val token: String,
        val fileId: Int,
        val sizeHint: Long,
        val mimeType: String,
    )

    private data class ByteRange(
        val start: Long,
        val end: Long,
        val isPartial: Boolean,
    )

    private fun readHttpRequest(input: BufferedInputStream): HttpRequest? {
        val requestLine = readAsciiLine(input) ?: return null
        if (requestLine.isBlank()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].trim().uppercase(Locale.US)
        val target = parts[1].trim()

        val headers = HashMap<String, String>()
        while (true) {
            val line = readAsciiLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                headers[key] = value
            }
        }
        return HttpRequest(method = method, target = target, headers = headers)
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (sawAny) sb.toString() else null
            }
            sawAny = true
            if (b == '\n'.code) {
                val len = sb.length
                if (len > 0 && sb[len - 1] == '\r') {
                    sb.setLength(len - 1)
                }
                return sb.toString()
            }
            sb.append(b.toChar())
            if (sb.length > 8192) throw EOFException("HTTP header line too long")
        }
    }

    private fun parseTarget(target: String): ParsedTarget? {
        val qIdx = target.indexOf('?')
        val path = if (qIdx >= 0) target.substring(0, qIdx) else target
        val query = if (qIdx >= 0) target.substring(qIdx + 1) else ""

        val segments = path.trim('/').split('/')
        if (segments.size != 3 || segments[0] != "stream") return null
        val token = segments[1]
        val fileId = segments[2].toIntOrNull() ?: return null

        var sizeHint = 0L
        var mimeType = "application/octet-stream"
        if (query.isNotBlank()) {
            for (pair in query.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val k = pair.substring(0, eq)
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                when (k) {
                    "size" -> sizeHint = v.toLongOrNull() ?: 0L
                    "mime" -> if (v.isNotBlank() && !v.contains('\r') && !v.contains('\n')) mimeType = v
                }
            }
        }
        return ParsedTarget(token = token, fileId = fileId, sizeHint = sizeHint, mimeType = mimeType)
    }

    private fun parseRangeHeader(rangeHeader: String?, totalSize: Long): ByteRange? {
        if (rangeHeader.isNullOrBlank()) {
            return ByteRange(start = 0L, end = totalSize - 1L, isPartial = false)
        }
        val trimmed = rangeHeader.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null
        val spec = trimmed.substring(6).substringBefore(',').trim()
        val dashIdx = spec.indexOf('-')
        if (dashIdx < 0) return null

        val startPart = spec.substring(0, dashIdx).trim()
        val endPart = spec.substring(dashIdx + 1).trim()

        return if (startPart.isEmpty()) {
            val suffix = endPart.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = (totalSize - suffix).coerceAtLeast(0L)
            ByteRange(start = start, end = totalSize - 1L, isPartial = true)
        } else {
            val start = startPart.toLongOrNull() ?: return null
            if (start < 0L || start >= totalSize) return null
            val end = if (endPart.isEmpty()) {
                totalSize - 1L
            } else {
                val parsedEnd = endPart.toLongOrNull() ?: return null
                if (parsedEnd < start) return null
                min(parsedEnd, totalSize - 1L)
            }
            ByteRange(start = start, end = end, isPartial = true)
        }
    }

    private fun writeSimpleResponse(
        output: BufferedOutputStream,
        code: Int,
        reason: String,
        body: String,
    ) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    companion object {
        private const val SOCKET_READ_TIMEOUT_MS = 15_000
        private const val STREAM_BUFFER_BYTES = 64 * 1024
    }
}
