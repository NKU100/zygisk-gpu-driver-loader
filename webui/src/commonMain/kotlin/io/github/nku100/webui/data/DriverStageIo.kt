package io.github.nku100.webui.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val DRIVER_ZIP_CHUNK_BYTES = 256 * 1024

internal expect class ArchiveSha256() {
    fun update(bytes: ByteArray)
    fun hexDigest(): String
}

internal interface DriverZipSource {
    val size: Long

    /** Return exactly [length] bytes, retrying short reads and failing on premature EOF. */
    suspend fun read(offset: Long, length: Int): ByteArray
}

internal interface DriverStageOutput {
    suspend fun write(bytes: ByteArray)
    fun close()
}

internal interface DriverStageIo : DriverZipSource {
    suspend fun archiveSha256(): String {
        val digest = ArchiveSha256()
        readRange(0, size) { digest.update(it) }
        return digest.hexDigest()
    }

    /** Consume exactly this raw Deflate stream, including its end marker, without accepting trailing data. */
    suspend fun inflate(offset: Long, compressedSize: Long, emit: suspend (ByteArray) -> Unit)
    suspend fun openFile(name: String): DriverStageOutput
    suspend fun finish(files: List<String>)
}

internal suspend fun DriverZipSource.readRange(offset: Long, length: Long, emit: suspend (ByteArray) -> Unit) {
    var position = offset
    val end = offset + length
    while (position < end) {
        currentCoroutineContext().ensureActive()
        val lengthToRead = minOf(DRIVER_ZIP_CHUNK_BYTES.toLong(), end - position).toInt()
        val bytes = read(position, lengthToRead)
        if (bytes.size != lengthToRead) throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
        emit(bytes)
        position += lengthToRead
    }
}

internal expect suspend fun <T> withDriverStageIo(
    path: String,
    stageDir: String,
    downloaded: Boolean,
    execute: RootCommand,
    block: suspend (DriverStageIo) -> T,
): T
