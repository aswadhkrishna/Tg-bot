package com.adolfstreamx.app.player

import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class TdlibDataSourceTest {

    @Test
    fun `bounded probe requests exact probe size instead of 4MB`() = runBlocking {
        val tmp = File.createTempFile("tdlib_probe_", ".mp4").apply {
            deleteOnExit()
            writeBytes(ByteArray(10 * 1024 * 1024))
        }
        val backend = FakeStreamBackend(backingFile = tmp, totalSize = tmp.length())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)

        backend.emitProgress(offset = 0L, prefix = 65_536L, active = true)
        delay(20L)

        val ds = TdlibDataSource(coordinator)
        val spec = DataSpec.Builder()
            .setUri(TdlibDataSource.buildUri(777, tmp.length()))
            .setPosition(0L)
            .setLength(65_536L)
            .build()
        val openedLen = ds.open(spec)
        assertEquals(65_536L, openedLen)
        assertEquals(0, backend.requestedRanges.size)

        ds.close()
        coordinator.shutdown()
        scope.cancel()
    }

    @Test
    fun `TdlibDataSource reads sequential bytes and supports backward seek`() = runBlocking {
        val raw = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val tmp = File.createTempFile("tdlib_ds_read_", ".mp4").apply {
            deleteOnExit()
            writeBytes(raw)
        }
        val backend = FakeStreamBackend(backingFile = tmp, totalSize = tmp.length())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)

        backend.emitProgress(offset = 0L, prefix = tmp.length(), active = false, completed = true)
        delay(20L)

        val ds = TdlibDataSource(coordinator)
        val uri = TdlibDataSource.buildUri(777, tmp.length())
        ds.open(DataSpec.Builder().setUri(uri).setPosition(1000L).setLength(4096L).build())

        val buf = ByteArray(1024)
        val readCount = ds.read(buf, 0, 1024)
        assertEquals(1024, readCount)
        assertEquals(raw[1000], buf[0])
        assertEquals(raw[2023], buf[1023])
        ds.close()

        ds.open(DataSpec.Builder().setUri(uri).setPosition(100L).setLength(512L).build())
        val backBuf = ByteArray(512)
        val backRead = ds.read(backBuf, 0, 512)
        assertEquals(512, backRead)
        assertEquals(raw[100], backBuf[0])
        ds.close()

        coordinator.shutdown()
        scope.cancel()
    }
}
