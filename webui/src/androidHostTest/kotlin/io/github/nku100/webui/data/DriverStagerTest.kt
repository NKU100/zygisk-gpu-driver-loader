package io.github.nku100.webui.data

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriverStagerTest {
    private val meta = """{"libraryName":"libtest.so","abi":"arm64-v8a"}""".encodeToByteArray()
    private val library = arm64ElfHeader() + ByteArray(300_011) { it.toByte() }
    private val note = "not extracted".encodeToByteArray()

    @Test
    fun stagesOnlyMetadataAndLibrariesButChecksAndCountsEveryByte() = runBlocking {
        val io = StoredZip(archive())
        val updates = mutableListOf<DriverImportProgress>()
        val staged = DriverStager.stage(io, ".stage-1", sha(io.bytes).uppercase(), updates::add)
        assertEquals(sha(io.bytes), staged.archiveSha256)
        assertEquals("libtest.so", staged.metaJson["libraryName"])
        assertEquals(3, staged.entries.size)
        assertEquals(mapOf("meta.json" to sha(meta), "libtest.so" to sha(library)), staged.fileHashes)
        assertContentEquals(meta, io.files["meta.json"]?.toByteArray())
        assertContentEquals(library, io.files["libtest.so"]?.toByteArray())
        assertEquals(staged.fileHashes.keys, io.files.keys)
        assertEquals(io.files.keys, io.closed)
        assertTrue(io.finished)
        assertEquals(DriverImportPhase.SAVING, updates.last().phase)
        val extracting = updates.filter { it.phase == DriverImportPhase.EXTRACTING && it.totalBytes != null }
        assertTrue(extracting.zipWithNext().all { (left, right) -> left.completedBytes <= right.completedBytes })
        assertEquals((meta.size + library.size + note.size).toLong(), extracting.last().totalBytes)
        assertEquals(extracting.last().totalBytes, extracting.last().completedBytes)
    }

    @Test
    fun rejectsWrongArchiveHashBeforeOpeningOutputs() = runBlocking {
        val io = StoredZip(archive())
        val failure = assertFailsWith<DriverStoreException> {
            DriverStager.stage(io, ".stage-1", "0".repeat(64)) {}
        }
        assertEquals(DriverArchiveError.INVALID_ARCHIVE_HASH, failure.code)
        assertTrue(io.files.isEmpty())
        assertFalse(io.finished)
    }

    @Test
    fun damagedIgnoredFileCannotFinishExtraction() = runBlocking {
        val zip = archive()
        val index = zip.toString(Charsets.ISO_8859_1).indexOf(String(note))
        require(index > 0)
        zip[index]++
        val io = StoredZip(zip)
        val updates = mutableListOf<DriverImportProgress>()
        val failure = assertFailsWith<DriverStoreException> {
            DriverStager.stage(io, ".stage-1", null, updates::add)
        }
        assertEquals(DriverArchiveError.INVALID_ZIP, failure.code)
        assertFalse(io.finished)
        assertTrue(updates.none { it.phase == DriverImportPhase.SAVING || it.completedBytes == it.totalBytes })
        assertEquals(io.files.keys, io.closed)
    }

    @Test
    fun rejectsMalformedMetadataAndEveryInvalidLibrary() = runBlocking {
        val samples = listOf(
            archive(metadata = meta + 0xff.toByte()) to DriverArchiveError.INVALID_META_JSON_ENTRY,
            archive(metadata = "{".encodeToByteArray()) to DriverArchiveError.INVALID_META_JSON_ENTRY,
            archive(extra = "invalid.so" to ByteArray(16)) to DriverArchiveError.UNSUPPORTED_ABI,
            archive(extra = "lib/sub.so" to library) to DriverArchiveError.LIBRARY_OUTSIDE_ROOT,
            archive(metadata = "{}".encodeToByteArray()) to DriverArchiveError.MISSING_LIBRARY_NAME,
        )
        for ((bytes, error) in samples) {
            val io = StoredZip(bytes)
            val failure = assertFailsWith<DriverStoreException> { DriverStager.stage(io, ".stage-1", null) {} }
            assertEquals(error, failure.code)
            assertFalse(io.finished)
            assertEquals(io.files.keys, io.closed)
        }
    }

    @Test
    fun closesFileOnCancellationOrFailedWrite() = runBlocking {
        for (error in listOf(CancellationException("cancel"), DriverStoreException(DriverArchiveError.STORAGE_ERROR))) {
            val io = StoredZip(archive(), error)
            assertEquals(error, assertFailsWith<Exception> { DriverStager.stage(io, ".stage-1", null) {} })
            assertEquals(setOf("meta.json"), io.closed)
            assertFalse(io.finished)
        }
    }

    private fun archive(metadata: ByteArray = meta, extra: Pair<String, ByteArray> = "notes.txt" to note): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            for ((name, bytes) in listOf("meta.json" to metadata, "libtest.so" to library, extra)) {
                zip.putNextEntry(ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return buffer.toByteArray()
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    private class StoredZip(val bytes: ByteArray, val failure: Exception? = null) : DriverStageIo {
        val files = mutableMapOf<String, ByteArrayOutputStream>()
        val closed = mutableSetOf<String>()
        var finished = false
        override val size = bytes.size.toLong()
        override suspend fun read(offset: Long, length: Int): ByteArray {
            check(length <= 256 * 1024)
            return bytes.copyOfRange(offset.toInt(), offset.toInt() + length)
        }
        override suspend fun inflate(offset: Long, compressedSize: Long, emit: suspend (ByteArray) -> Unit) =
            error("Unexpected Deflate stream")
        override suspend fun openFile(name: String): DriverStageOutput {
            val out = ByteArrayOutputStream()
            check(files.put(name, out) == null)
            return object : DriverStageOutput {
                override suspend fun write(bytes: ByteArray) {
                    failure?.let { throw it }
                    out.write(bytes)
                }
                override fun close() {
                    check(closed.add(name))
                }
            }
        }
        override suspend fun finish(files: List<String>) {
            check(files.toSet() == closed)
            finished = true
        }
    }
}
