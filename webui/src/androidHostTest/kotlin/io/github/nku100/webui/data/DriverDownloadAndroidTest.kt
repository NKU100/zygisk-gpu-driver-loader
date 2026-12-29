package io.github.nku100.webui.data

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DriverDownloadAndroidTest {
    private inline fun sandbox(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("driver-transfer-").toFile()
        try {
            test(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun snapshotRequiresAnExactSizeAcrossBufferBoundaries() = runBlocking {
        sandbox { directory ->
            val file = File(directory, "snapshot.zip")
            val bytes = ByteArray(128 * 1024 + 17) { it.toByte() }
            copyDownload(bytes.inputStream(), file, bytes.size.toLong())
            assertContentEquals(bytes, file.readBytes())
            for (delta in listOf(-1, 1)) {
                assertFailsWith<IllegalStateException> {
                    copyDownload(bytes.inputStream(), file, bytes.size.toLong() + delta)
                }
            }
        }
    }

    @Test
    fun cancelledCopyDoesNotReadAnotherChunk() = runBlocking {
        val job = launch {
            sandbox { directory ->
                val input = ByteArray(10).inputStream()
                cancel()
                try {
                    copyDownload(input, File(directory, "snapshot.zip"), 10)
                } finally {
                    assertEquals(10, input.available())
                }
            }
        }
        job.join()
        assertTrue(job.isCancelled)
    }

    @Test
    fun cleanupPreservesAnImmediateRetryAndOtherFiles() = sandbox { directory ->
        val key = "a".repeat(32)
        val retry = "b".repeat(32)
        val kept = setOf("$retry.zip", ".$retry.zip.js", "$key.zip.bak", "index.json")
        for (name in kept + setOf("$key.zip", ".$key.zip.js")) File(directory, name).writeText("keep")
        removeTransferCache(directory, key)
        removeTransferCache(directory, key)
        assertFailsWith<IllegalArgumentException> { removeTransferCache(directory, "../$retry") }
        assertEquals(kept, directory.list()!!.toSet())
    }
}
