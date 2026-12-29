package io.github.nku100.webui.platform

import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverImportResult
import io.github.nku100.webui.data.DriverSources
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DriverZipPickerTest {
    @Test
    fun providerNameNeverBecomesTheCachePathAndUnknownSizeCanStream() = withCache { dir ->
        val bytes = ByteArray(196_613) { it.toByte() }
        val name = "../驱动 O'Brien.zip"
        val rejection = DriverImportResult.Rejected(DriverArchiveError.INVALID_ARCHIVE_HASH)
        val result = importDocument(dir, name, null, { bytes.inputStream() }) { path, displayName ->
            assertEquals(name, displayName)
            assertEquals(dir, File(path).parentFile)
            assertContentEquals(bytes, File(path).readBytes())
            rejection
        }
        assertEquals(rejection, result)
    }

    @Test
    fun shortReadsReportActualBytesAndPreserveUnknownTotalBeforeStaging() = withCache { dir ->
        for (size in listOf(7L, null)) {
            val stream = object : ByteArrayInputStream(ByteArray(7)) {
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                    super.read(bytes, offset, minOf(3, length))
            }
            val progress = mutableListOf<Long>()
            var staged = false
            importDocument(dir, "driver.zip", size, { stream }, onReading = { name, copied, total ->
                assertEquals("driver.zip", name)
                assertEquals(size, total)
                assertTrue(!staged)
                progress += copied
            }) { path, _ ->
                staged = true
                assertEquals(listOf(0L, 3L, 6L, 7L), progress)
                assertEquals(7L, File(path).length())
                DriverImportResult.Rejected(DriverArchiveError.INVALID_ZIP)
            }
            assertTrue(staged)
        }
    }

    @Test
    fun invalidProviderSizesDoNotReachStaging() = withCache { dir ->
        for (size in listOf(0L, DriverSources.MAX_ARCHIVE_BYTES + 1)) {
            val result = importDocument(dir, "test.zip", size, { error("must not open") }) { _, _ ->
                error("must not stage")
            }
            assertEquals(DriverImportResult.Rejected(DriverArchiveError.INVALID_ZIP), result)
        }
        for (size in listOf(null, 2L, 4L)) {
            val bytes = if (size == null) byteArrayOf() else byteArrayOf(1, 2, 3)
            val result = importDocument(dir, "test.zip", size, { bytes.inputStream() }) { _, _ ->
                error("must not stage")
            }
            assertTrue(result is DriverImportResult.Rejected)
        }
    }

    @Test
    fun readErrorClosesInputAndRemovesPartialCopy() = withCache { dir ->
        var closed = false
        var written = false
        val source = object : InputStream() {
            override fun read(): Int = error("expected buffered copy")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (written) throw IOException("provider disconnected")
                written = true
                return length
            }

            override fun close() { closed = true }
        }
        assertFailsWith<IOException> {
            importDocument(dir, "test.zip", null, { source }) { _, _ -> error("must not stage") }
        }
        assertTrue(closed)
    }

    @Test
    fun missingStreamRejectsAndRemovesEmptyFile() = withCache { dir ->
        val result = importDocument(dir, "test.zip", 7, { null }) { _, _ -> error("must not stage") }
        assertEquals(DriverImportResult.Rejected(DriverArchiveError.STORAGE_ERROR), result)
    }

    @Test
    fun cancellationDuringStageRemovesOnlyOurOwnFile() = withCache { dir ->
        val unrelated = File(dir, "existing.zip").apply { writeText("keep") }
        assertFailsWith<CancellationException> {
            importDocument(dir, "existing.zip", 1, { byteArrayOf(1).inputStream() }) { _, _ ->
                throw CancellationException()
            }
        }
        assertEquals("keep", unrelated.readText())
        unrelated.delete()
    }

    private fun withCache(block: suspend (File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("driver-zip").toFile()
        try {
            block(dir)
            assertTrue(dir.listFiles()!!.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
