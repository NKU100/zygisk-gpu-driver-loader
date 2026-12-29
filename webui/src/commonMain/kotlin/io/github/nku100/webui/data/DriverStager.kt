package io.github.nku100.webui.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Validates the owned, closed ZIP and hashes the original bytes independently of root storage. */
internal object DriverStager {
    suspend fun stage(
        io: DriverStageIo,
        stageName: String,
        expectedSha256: String?,
        onProgress: (DriverImportProgress) -> Unit,
    ): DriverStagedImport {
        if (io.size !in 1..DriverSources.MAX_ARCHIVE_BYTES) invalid()
        val archiveHash = io.archiveSha256()
        if (expectedSha256 != null && !archiveHash.equals(expectedSha256, ignoreCase = true)) {
            throw DriverStoreException(DriverArchiveError.INVALID_ARCHIVE_HASH)
        }

        val entries = readDriverZipDirectory(io)
        val total = entries.sumOf { it.size }
        val hashes = linkedMapOf<String, String>()
        var meta = emptyMap<String, String>()
        var completed = 0L
        onProgress(DriverImportProgress(DriverImportPhase.EXTRACTING, 0, total))
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            val path = entry.file.path
            val isMeta = path == "meta.json" && entry.file.isRegularFile
            val isLibrary = entry.file.isRegularFile && '/' !in path && path.endsWith(".so")
            val capture = when {
                isMeta -> ByteArray(entry.size.toInt()) // Bounded by the directory's 64 KiB limit.
                isLibrary -> ByteArray(minOf(entry.size, DriverElfHeader.SIZE.toLong()).toInt())
                else -> null
            }
            val hash = if (capture != null) ArchiveSha256() else null
            val output = if (capture != null) io.openFile(path) else null
            try {
                entry.consume(io) { bytes, offset ->
                    if (bytes.size > total - completed) invalid()
                    if (capture != null && offset < capture.size) {
                        bytes.copyInto(capture, offset, 0, minOf(bytes.size, capture.size - offset))
                    }
                    hash?.update(bytes)
                    output?.write(bytes)
                    completed += bytes.size
                    // Reserve completion until the last CRC, library and metadata have all passed.
                    if (completed < total) {
                        onProgress(DriverImportProgress(DriverImportPhase.EXTRACTING, completed, total))
                    }
                }
            } finally {
                output?.close()
            }
            if (capture == null) continue
            if (isMeta) {
                val text = try {
                    capture.decodeToString(throwOnInvalidSequence = true)
                } catch (_: CharacterCodingException) {
                    throw DriverStoreException(DriverArchiveError.INVALID_META_JSON_ENTRY)
                }
                meta = DriverRepository.parseMeta(text)
            } else if (!DriverElfHeader.isArm64Library(capture)) {
                throw DriverStoreException(DriverArchiveError.UNSUPPORTED_ABI)
            }
            hashes[path] = checkNotNull(hash).hexDigest()
        }
        val files = entries.map { it.file }
        val validation = DriverArchivePolicy.validate(archiveHash, files, meta)
        if (validation is DriverImportResult.Rejected) throw DriverStoreException(validation.error)
        if (completed != total) invalid()
        currentCoroutineContext().ensureActive()
        onProgress(DriverImportProgress(DriverImportPhase.EXTRACTING, total, total))
        onProgress(DriverImportProgress(DriverImportPhase.SAVING))
        io.finish(hashes.keys.toList())
        return DriverStagedImport(archiveHash, files, meta, hashes, stageName)
    }

    private suspend fun DriverZipEntry.consume(
        io: DriverStageIo,
        emit: suspend (ByteArray, Int) -> Unit,
    ) {
        var written = 0L
        var crc = -1
        val consume: suspend (ByteArray) -> Unit = { bytes ->
            currentCoroutineContext().ensureActive()
            if (bytes.size > size - written) invalid()
            for (byte in bytes) crc = (crc ushr 8) xor crcTable[(crc xor byte.toInt()) and 255]
            emit(bytes, written.toInt())
            written += bytes.size
        }
        when (method) {
            0 -> io.readRange(offset, compressedSize, consume)
            8 -> io.inflate(offset, compressedSize, consume)
            else -> invalid()
        }
        if (written != size || crc.inv().toUInt().toLong() != crc32) invalid()
    }

    private val crcTable = IntArray(256) { value ->
        var crc = value
        repeat(8) { crc = (crc ushr 1) xor if (crc and 1 != 0) 0xedb88320.toInt() else 0 }
        crc
    }

    private fun invalid(): Nothing = throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
}
