package io.github.nku100.webui.data

import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriverZipDirectoryTest {
    @Test
    fun readsStoredEntriesDirectoriesCp437AndDataDescriptors() = runBlocking {
        val archive = zipOf(
            Entry("drivers/", directory = true, unixMode = 0x81a4),
            Entry("drivers/readme.txt", byteArrayOf(3)),
            Entry("compressed.txt", byteArrayOf(4, 5), method = 8),
            Entry("caf\u00e9.txt", "x".encodeToByteArray(), utf8 = false, descriptor = true),
            Entry("驱动.txt", byteArrayOf(2), descriptor = true, descriptorSignature = false),
        )

        val entries = readDriverZipDirectory(MemoryZip(archive, maxChunk = 2))

        assertEquals(listOf("drivers", "drivers/readme.txt", "compressed.txt", "caf\u00e9.txt", "驱动.txt"), entries.map { it.file.path })
        assertFalse(entries[0].file.isRegularFile)
        assertTrue(entries[1].file.isRegularFile)
        assertEquals(8, entries[2].method)
        assertEquals(2L, entries[2].size)
        assertEquals(1L, entries[3].size)
        assertEquals(crc32(byteArrayOf('x'.code.toByte())), entries[3].crc32)
        assertEquals(0, entries[3].method)
        assertEquals('x'.code.toByte(), archive[entries[3].offset.toInt()])
    }

    @Test
    fun rejectsTraversalDuplicateAndFileParentConflicts() = runBlocking {
        for (entries in listOf(
            listOf(Entry("../escape", byteArrayOf(1))),
            listOf(Entry("C:/escape", byteArrayOf(1))),
            listOf(Entry("/absolute", byteArrayOf(1))),
            listOf(Entry("back\\slash", byteArrayOf(1))),
            listOf(Entry("empty//component", byteArrayOf(1))),
            listOf(Entry("control\u0001", byteArrayOf(1))),
            listOf(Entry("same", byteArrayOf(1)), Entry("same", byteArrayOf(2))),
            listOf(Entry("parent/child"), Entry("parent.A"), Entry("parent")),
        )) {
            assertInvalid(zipOf(*entries.toTypedArray()))
        }
    }

    @Test
    fun rejectsEncryptedZip64AndUnsupportedUnixFileTypes() = runBlocking {
        assertInvalid(zipOf(Entry("encrypted", byteArrayOf(1), flags = 1)))
        assertInvalid(zipOf(Entry("link", byteArrayOf(1), unixMode = 0xA1FF)))
        assertInvalid(zipOf(Entry("pipe", byteArrayOf(1), unixMode = 0x11A4)))

        val zip64 = zipOf(Entry("file", byteArrayOf(1)))
        val central = findSig(zip64, 0x02014b50)
        put32(zip64, central + 20, 0xffff_ffffL)
        assertInvalid(zip64)
    }

    @Test
    fun rejectsMalformedLocalHeaderDescriptorAndCentralDirectoryBounds() = runBlocking {
        val localMismatch = zipOf(Entry("file", byteArrayOf(1)))
        localMismatch[30] = 'X'.code.toByte()
        assertInvalid(localMismatch)

        val badDescriptor = zipOf(Entry("file", byteArrayOf(1), descriptor = true))
        val descriptor = findSig(badDescriptor, 0x08074b50)
        badDescriptor[descriptor + 4] = 0
        assertInvalid(badDescriptor)

        val badCentral = zipOf(Entry("file", byteArrayOf(1)))
        val eocd = findSig(badCentral, 0x06054b50)
        put32(badCentral, eocd + 16, 0xffff_ff00L)
        assertInvalid(badCentral)
    }

    @Test
    fun rejectsCentralEntriesBeyondDeclaredDirectoryAndOverlappingLocals() = runBlocking {
        val shortDirectory = zipOf(Entry("file", byteArrayOf(1)))
        val eocd = findSig(shortDirectory, 0x06054b50)
        put32(shortDirectory, eocd + 12, 1)
        assertInvalid(shortDirectory)

        val overlap = zipOf(Entry("one", byteArrayOf(1)), Entry("two", byteArrayOf(2)))
        val first = findSig(overlap, 0x02014b50)
        val second = findSig(overlap, 0x02014b50, first + 4)
        put32(overlap, second + 42, 0)
        assertInvalid(overlap)
    }

    @Test
    fun checksBothSidesOfDeclaredExpansionMetadataLibraryAndEntryLimits() = runBlocking {
        val max = 512L * 1024 * 1024
        val expanded = zipOf(Entry("file", byteArrayOf(1), method = 8))
        val central = findSig(expanded, 0x02014b50)
        for (size in listOf(max, max + 1)) {
            put32(expanded, 22, size)
            put32(expanded, central + 24, size)
            if (size == max) assertEquals(max, readDriverZipDirectory(MemoryZip(expanded)).single().size)
            else assertInvalid(expanded)
        }
        val meta = zipOf(Entry("meta.json", ByteArray(64 * 1024)))
        assertEquals(65536L, readDriverZipDirectory(MemoryZip(meta)).single().size)
        assertInvalid(zipOf(Entry("meta.json", ByteArray(64 * 1024 + 1))))
        val libraries = Array(128) { Entry("lib$it.so", byteArrayOf(1)) }
        assertEquals(128, readDriverZipDirectory(MemoryZip(zipOf(*libraries))).size)
        assertInvalid(zipOf(*libraries, Entry("extra.so", byteArrayOf(1))))
        val files = Array(4096) { Entry("file$it") }
        assertEquals(4096, readDriverZipDirectory(MemoryZip(zipOf(*files))).size)
        assertInvalid(zipOf(*files, Entry("extra")))
    }

    @Test
    fun readsFourMiBCentralDirectoryInBoundedChunksAndRejectsOneExtraByte() = runBlocking {
        // 64 central records, each with a 46-byte header, two-byte name and padded comment.
        fun padded(extra: Int) = zipOf(*Array(64) {
            Entry((it + 10).toString(), commentSize = 65536 - 48 + if (it == 0) extra else 0)
        })
        assertEquals(64, readDriverZipDirectory(MemoryZip(padded(0))).size)
        assertInvalid(padded(1))
    }

    @Test
    fun checksArchiveLimitBeforeReadingAndAllowsExactLimit() = runBlocking {
        fun sparse(total: Long): DriverZipSource {
            val zip = zipOf(Entry("file"))
            val start = total - zip.size
            val directory = findSig(zip, 0x02014b50)
            put32(zip, directory + 42, start)
            put32(zip, findSig(zip, 0x06054b50) + 16, start + directory)
            return object : DriverZipSource {
                override val size = total
                override suspend fun read(offset: Long, length: Int): ByteArray {
                    check(total <= DriverSources.MAX_ARCHIVE_BYTES)
                    val pos = (offset - start).toInt()
                    return ByteArray(length) { zip.getOrNull(pos + it) ?: 0 }
                }
            }
        }
        assertEquals("file", readDriverZipDirectory(sparse(512L * 1024 * 1024)).single().file.path)
        val error = assertFailsWith<DriverStoreException> {
            readDriverZipDirectory(sparse(512L * 1024 * 1024 + 1))
        }
        assertEquals(DriverArchiveError.INVALID_ZIP, error.code)
    }

    private suspend fun assertInvalid(bytes: ByteArray) {
        val error = assertFailsWith<DriverStoreException> { readDriverZipDirectory(MemoryZip(bytes)) }
        assertEquals(DriverArchiveError.INVALID_ZIP, error.code)
    }
}

private class MemoryZip(
    override val size: Long,
    private val bytes: ByteArray,
    private val maxChunk: Int = Int.MAX_VALUE,
) : DriverZipSource {
    constructor(bytes: ByteArray, maxChunk: Int = Int.MAX_VALUE) : this(bytes.size.toLong(), bytes, maxChunk)

    override suspend fun read(offset: Long, length: Int): ByteArray {
        require(offset >= 0 && length in 0..256 * 1024 && offset + length <= size)
        val end = minOf(offset + minOf(length, maxChunk).toLong(), size).toInt()
        return bytes.copyOfRange(offset.toInt(), end)
    }
}

private data class Entry(
    val name: String,
    val data: ByteArray = byteArrayOf(),
    val directory: Boolean = false,
    val utf8: Boolean = true,
    val flags: Int = 0,
    val commentSize: Int = 0,
    val descriptor: Boolean = false,
    val descriptorSignature: Boolean = true,
    val method: Int = 0,
    val unixMode: Int = if (directory) 0x41ed else 0x81a4,
)

private fun zipOf(vararg entries: Entry): ByteArray {
    val out = Bytes()
    val central = Bytes()
    for (entry in entries) {
        val name = if (entry.utf8) entry.name.encodeToByteArray() else {
            entry.name.toByteArray(charset("IBM437"))
        }
        val compressed = if (entry.method == 8) rawDeflate(entry.data) else entry.data
        val flags = entry.flags or (if (entry.utf8) 0x800 else 0) or (if (entry.descriptor) 8 else 0)
        val crc = crc32(entry.data)
        val offset = out.size
        out.u32(0x04034b50); out.u16(20); out.u16(flags); out.u16(entry.method); out.u16(0); out.u16(0)
        out.u32(if (entry.descriptor) 0 else crc)
        out.u32(if (entry.descriptor) 0 else compressed.size)
        out.u32(if (entry.descriptor) 0 else entry.data.size)
        out.u16(name.size); out.u16(0); out.write(name); out.write(compressed)
        if (entry.descriptor) {
            if (entry.descriptorSignature) out.u32(0x08074b50)
            out.u32(crc); out.u32(compressed.size); out.u32(entry.data.size)
        }
        central.u32(0x02014b50); central.u16((3 shl 8) or 20); central.u16(20); central.u16(flags)
        central.u16(entry.method); central.u16(0); central.u16(0); central.u32(crc)
        central.u32(compressed.size); central.u32(entry.data.size)
        central.u16(name.size); central.u16(0); central.u16(entry.commentSize); central.u16(0); central.u16(0)
        central.u32(entry.unixMode.toLong() shl 16); central.u32(offset.toLong()); central.write(name)
        if (entry.commentSize > 0) central.write(ByteArray(entry.commentSize))
    }
    val centralOffset = out.size
    out.write(central.bytes())
    out.u32(0x06054b50); out.u16(0); out.u16(0); out.u16(entries.size); out.u16(entries.size)
    out.u32(central.size.toLong()); out.u32(centralOffset.toLong()); out.u16(0)
    return out.bytes()
}

private class Bytes {
    private val data = ByteArrayOutputStream()
    val size get() = data.size()
    fun write(bytes: ByteArray) { data.write(bytes) }
    fun u16(value: Int) { data.write(value); data.write(value ushr 8) }
    fun u32(value: Int) = u32(value.toLong())
    fun u32(value: Long) { u16(value.toInt()); u16((value ushr 16).toInt()) }
    fun bytes() = data.toByteArray()
}

private fun crc32(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

private fun rawDeflate(bytes: ByteArray): ByteArray {
    val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
    return try {
        deflater.setInput(bytes)
        deflater.finish()
        val output = ByteArray(bytes.size + 64)
        output.copyOf(deflater.deflate(output))
    } finally {
        deflater.end()
    }
}

private fun findSig(bytes: ByteArray, signature: Int, from: Int = 0): Int {
    for (index in from..bytes.size - 4) {
        if ((0..3).all { bytes[index + it] == (signature ushr (8 * it)).toByte() }) return index
    }
    error("signature not found")
}

private fun put32(bytes: ByteArray, offset: Int, value: Long) {
    repeat(4) { bytes[offset + it] = (value ushr (it * 8)).toByte() }
}
