package io.github.nku100.webui.data

internal data class DriverZipEntry(
    val file: DriverFileInfo,
    val offset: Long,
    val compressedSize: Long,
    val size: Long,
    val method: Int,
    val crc32: Long,
)

private const val MAX_CENTRAL_SIZE = 4L * 1024 * 1024
private const val MAX_ENTRIES = 4096
private const val MAX_LIBRARIES = 128
private const val MAX_META_SIZE = 64L * 1024
private const val UTF8_FLAG = 1 shl 11
private const val DESCRIPTOR_FLAG = 1 shl 3

internal suspend fun readDriverZipDirectory(source: DriverZipSource): List<DriverZipEntry> {
    if (source.size < 22 || source.size > DriverSources.MAX_ARCHIVE_BYTES) invalidZip()
    val tailLength = minOf(source.size, 22L + 65535).toInt()
    val tailOffset = source.size - tailLength
    val tail = source.readExact(tailOffset, tailLength)
    var end = tail.size - 22
    while (end >= 0 && (tail.u32(end) != 0x06054b50L || end + 22 + tail.u16(end + 20) != tail.size)) end--
    if (end < 0) invalidZip()
    val endOffset = tailOffset + end
    val disk = tail.u16(end + 4)
    val centralDisk = tail.u16(end + 6)
    val diskEntries = tail.u16(end + 8)
    val count = tail.u16(end + 10)
    val centralSize = tail.u32(end + 12)
    val centralOffset = tail.u32(end + 16)
    if (disk != 0 || centralDisk != 0 || diskEntries != count || count == 0xffff ||
        centralSize == 0xffff_ffffL || centralOffset == 0xffff_ffffL) invalidZip()
    if (count > MAX_ENTRIES || centralSize > MAX_CENTRAL_SIZE ||
        centralOffset > endOffset || centralSize != endOffset - centralOffset) invalidZip()

    val central = source.readExact(centralOffset, centralSize.toInt())
    val entries = ArrayList<ParsedEntry>(count)
    val byPath = HashMap<String, Boolean>(count)
    var cursor = 0
    var expandedTotal = 0L
    var libraries = 0
    repeat(count) {
        if (cursor > central.size - 46 || central.u32(cursor) != 0x02014b50L) invalidZip()
        val version = central.u16(cursor + 6)
        val flags = central.u16(cursor + 8)
        val method = central.u16(cursor + 10)
        val crc = central.u32(cursor + 16)
        val compressed = central.u32(cursor + 20)
        val size = central.u32(cursor + 24)
        val nameLength = central.u16(cursor + 28)
        val extraLength = central.u16(cursor + 30)
        val commentLength = central.u16(cursor + 32)
        val startDisk = central.u16(cursor + 34)
        val external = central.u32(cursor + 38)
        val localOffset = central.u32(cursor + 42)
        val fullLength = 46L + nameLength + extraLength + commentLength
        if (version > 20 || startDisk != 0 || compressed == 0xffff_ffffL || size == 0xffff_ffffL ||
            localOffset == 0xffff_ffffL || fullLength > central.size - cursor) invalidZip()
        if ((flags and (UTF8_FLAG or DESCRIPTOR_FLAG or 0x0006).inv()) != 0 ||
            method != 0 && method != 8 || method == 0 && (flags and 0x0006) != 0) invalidZip()
        if (size > DriverSources.MAX_ARCHIVE_BYTES - expandedTotal) invalidZip()
        expandedTotal += size

        val nameStart = cursor + 46
        val nameBytes = central.copyOfRange(nameStart, nameStart + nameLength)
        validateExtra(central, nameStart + nameLength, nameStart + nameLength + extraLength)
        val name = decodeName(nameBytes, flags)
        val slash = name.endsWith('/')
        val path = name.removeSuffix("/")
        if (path.isEmpty() || path.startsWith('/') || path.startsWith('\\') || '\\' in path ||
            path.any { it.isISOControl() } ||
            (path.length >= 3 && path[0].isLetter() && path[1] == ':' && path[2] == '/') ||
            path.split('/').any { it.isEmpty() || it == "." || it == ".." }) invalidZip()

        val type = ((external ushr 16).toInt()) and 0xf000
        val regular = when {
            type == 0 || type == 0x8000 -> !slash
            type == 0x4000 && slash -> false
            else -> invalidZip()
        }
        if (!regular && (compressed != 0L || size != 0L)) invalidZip()
        if (byPath.put(path, regular) != null) invalidZip()
        if (regular && '/' !in path && path.endsWith(".so")) {
            if (++libraries > MAX_LIBRARIES || size == 0L) invalidZip()
        }
        if (regular && path == "meta.json" && size !in 1..MAX_META_SIZE) invalidZip()

        if (localOffset >= centralOffset || centralOffset - localOffset < 30) invalidZip()
        val local = source.readExact(localOffset, 30)
        if (local.u32(0) != 0x04034b50L || local.u16(4) > 20 || local.u16(6) != flags ||
            local.u16(8) != method || local.u16(26) != nameLength) invalidZip()
        val localNameExtraSize = local.u16(26) + local.u16(28)
        val dataOffset = localOffset + 30L + localNameExtraSize
        if (dataOffset < localOffset || dataOffset > centralOffset || compressed > centralOffset - dataOffset) invalidZip()
        val localTail = source.readExact(localOffset + 30, localNameExtraSize)
        if (!localNameMatches(localTail, nameLength, nameBytes)) invalidZip()
        validateExtra(localTail, nameLength, localTail.size)
        val localCrc = local.u32(14)
        val localCompressed = local.u32(18)
        val localSize = local.u32(22)
        if ((flags and DESCRIPTOR_FLAG) == 0) {
            if (localCrc != crc || localCompressed != compressed || localSize != size) invalidZip()
        } else if (localCrc != 0L && localCrc != crc ||
            localCompressed != 0L && localCompressed != compressed || localSize != 0L && localSize != size ||
            localCompressed == 0xffff_ffffL || localSize == 0xffff_ffffL) invalidZip()

        val entry = ParsedEntry(
            DriverZipEntry(DriverFileInfo(path, regular), dataOffset, compressed, size, method, crc),
            localOffset,
            dataOffset + compressed,
            flags,
        )
        entries += entry
        cursor += fullLength.toInt()
    }
    if (cursor != central.size) invalidZip()

    val sorted = entries.sortedBy { it.localOffset }
    for (index in sorted.indices) {
        val entry = sorted[index]
        val boundary = sorted.getOrNull(index + 1)?.localOffset ?: centralOffset
        if (entry.localOffset >= boundary || entry.dataEnd > boundary) invalidZip()
        if ((entry.flags and DESCRIPTOR_FLAG) != 0) {
            val descriptor = source.readExact(entry.dataEnd, minOf(16L, boundary - entry.dataEnd).toInt())
            val info = entry.value
            val unsigned = descriptor.size >= 12 && descriptor.u32(0) == info.crc32 &&
                descriptor.u32(4) == info.compressedSize && descriptor.u32(8) == info.size
            val signed = descriptor.size >= 16 && descriptor.u32(0) == 0x08074b50L &&
                descriptor.u32(4) == info.crc32 && descriptor.u32(8) == info.compressedSize &&
                descriptor.u32(12) == info.size
            if (!unsigned && !signed) invalidZip()
        }
    }
    // Sorting with the separator makes a file immediately precede any of its descendants.
    val paths = byPath.keys.map { "$it/" }.sorted()
    for (index in 1 until paths.size) {
        val parent = paths[index - 1]
        if (paths[index].startsWith(parent) && byPath[parent.dropLast(1)] == true) invalidZip()
    }
    return entries.map { it.value }
}

private data class ParsedEntry(
    val value: DriverZipEntry,
    val localOffset: Long,
    val dataEnd: Long,
    val flags: Int,
)

private suspend fun DriverZipSource.readExact(offset: Long, length: Int): ByteArray {
    if (offset < 0 || length < 0 || offset > size || length.toLong() > size - offset) invalidZip()
    if (length == 0) return ByteArray(0)
    val first = read(offset, minOf(length, DRIVER_ZIP_CHUNK_BYTES))
    if (first.size == length) return first
    if (first.isEmpty() || first.size > minOf(length, DRIVER_ZIP_CHUNK_BYTES)) invalidZip()
    val output = first.copyOf(length)
    var done = first.size
    while (done < length) {
        val requested = minOf(length - done, DRIVER_ZIP_CHUNK_BYTES)
        val chunk = read(offset + done, requested)
        if (chunk.isEmpty() || chunk.size > requested) invalidZip()
        chunk.copyInto(output, done)
        done += chunk.size
    }
    return output
}

private fun localNameMatches(localTail: ByteArray, nameLength: Int, name: ByteArray): Boolean =
    localTail.size >= nameLength && name.indices.all { localTail[it] == name[it] }

private fun validateExtra(bytes: ByteArray, from: Int, end: Int) {
    var cursor = from
    while (cursor < end) {
        if (cursor > end - 4) invalidZip()
        val id = bytes.u16(cursor)
        val length = bytes.u16(cursor + 2)
        cursor += 4
        if (length > end - cursor || id == 1) invalidZip()
        cursor += length
    }
}

private fun decodeName(bytes: ByteArray, flags: Int): String = try {
    if ((flags and UTF8_FLAG) != 0) bytes.decodeToString(throwOnInvalidSequence = true)
    else buildString(bytes.size) {
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            append(if (value < 128) value.toChar() else CP437[value - 128])
        }
    }
} catch (_: Exception) {
    invalidZip()
}

private fun ByteArray.u16(offset: Int): Int =
    (this[offset].toInt() and 0xff) or ((this[offset + 1].toInt() and 0xff) shl 8)

private fun ByteArray.u32(offset: Int): Long =
    u16(offset).toLong() or (u16(offset + 2).toLong() shl 16)

private fun invalidZip(): Nothing = throw DriverStoreException(DriverArchiveError.INVALID_ZIP)

private const val CP437 =
    "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■ "
