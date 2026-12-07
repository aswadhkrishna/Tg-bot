package com.adolfstreamx.app.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class TdlibLoopbackHttpServerTest {

    @Test(timeout = 15_000L)
    fun `loopback bridge serves HEAD and HTTP Range 206 without full-file download`() = runBlocking {
        val totalBytes = 2 * 1024 * 1024
        val payload = ByteArray(totalBytes) { (it * 31 % 251).toByte() }
        val tmp = File.createTempFile("tdlib_loopback_", ".mkv").apply {
            deleteOnExit()
            writeBytes(payload)
        }
        val backend = FakeStreamBackend(backingFile = tmp, totalSize = tmp.length())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(
            backend = backend,
            nanoClock = System::nanoTime,
            scope = scope,
        )
        val server = TdlibLoopbackHttpServer(coordinator)

        try {
            val streamUrl = server.buildStreamUri(777, tmp.length(), "video/x-matroska").toString()
            assertTrue(streamUrl.startsWith("http://127.0.0.1:"))

            // 1. HEAD request verifies range support & size without downloading
            val headConn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 5_000
                readTimeout = 5_000
            }
            assertEquals(200, headConn.responseCode)
            assertEquals("bytes", headConn.getHeaderField("Accept-Ranges"))
            assertEquals(totalBytes.toString(), headConn.getHeaderField("Content-Length"))
            headConn.disconnect()
            assertEquals(0, backend.requestedRanges.size)

            // 2. Unauthorized token is rejected
            val badUrl = streamUrl.replace("/stream/", "/stream/badtoken_")
            val badConn = (URL(badUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
            }
            assertEquals(403, badConn.responseCode)
            badConn.disconnect()

            // 3. Emit initial 256 KB header prefix (MKV EBML/Tracks) and request Range 0..65535
            backend.emitProgress(offset = 0L, prefix = 262_144L, active = true)
            delay(30L)

            val rangeConn1 = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                setRequestProperty("Range", "bytes=0-65535")
            }
            assertEquals(206, rangeConn1.responseCode)
            assertEquals("bytes 0-65535/$totalBytes", rangeConn1.getHeaderField("Content-Range"))
            val headSlice = rangeConn1.inputStream.readBytes()
            rangeConn1.disconnect()
            assertArrayEquals(payload.copyOfRange(0, 65_536), headSlice)

            // 4. Seek near tail (e.g. MKV Cues at end of file) without downloading middle 1.5 MB!
            // Run emitter on Dispatchers.IO so blocking HttpURLConnection.readBytes() does not starve it.
            val tailStart = totalBytes - 16_384
            val tailEnd = totalBytes - 1
            launch(Dispatchers.IO) {
                delay(40L)
                backend.emitProgress(offset = tailStart.toLong(), prefix = 16_384L, active = true)
            }
            val rangeConn2 = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                setRequestProperty("Range", "bytes=$tailStart-$tailEnd")
            }
            assertEquals(206, rangeConn2.responseCode)
            val tailSlice = rangeConn2.inputStream.readBytes()
            rangeConn2.disconnect()
            assertArrayEquals(payload.copyOfRange(tailStart, tailEnd + 1), tailSlice)

            assertTrue(
                "Expected tail seek to request TDLib at tailStart=$tailStart, got ${backend.requestedRanges}",
                backend.requestedRanges.any { it.first == tailStart.toLong() }
            )
            assertEquals(65_536L + 16_384L, server.totalBytesServed)
        } finally {
            server.stop()
            coordinator.shutdown()
            scope.cancel()
        }
    }
}
