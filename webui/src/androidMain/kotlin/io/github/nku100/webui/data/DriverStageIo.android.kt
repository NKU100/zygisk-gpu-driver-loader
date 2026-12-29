package io.github.nku100.webui.data

import io.github.nku100.webui.platform.PlatformBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.DataFormatException
import java.util.zip.Inflater

private const val ZIP_BUFFER_SIZE = 128 * 1024

internal actual class ArchiveSha256 actual constructor() {
    private val digest = MessageDigest.getInstance("SHA-256")
    actual fun update(bytes: ByteArray) = digest.update(bytes)
    actual fun hexDigest(): String = digest.digest().toHexString()
}

internal actual suspend fun <T> withDriverStageIo(
    path: String,
    stageDir: String,
    downloaded: Boolean,
    execute: RootCommand,
    block: suspend (DriverStageIo) -> T,
): T {
    val cacheDir = PlatformBridge.appContext?.cacheDir
        ?: throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
    return withAndroidDriverStageIo(cacheDir, path, stageDir, downloaded, execute, block)
}

internal suspend fun <T> withAndroidDriverStageIo(
    cacheDir: File,
    path: String,
    stageDir: String,
    downloaded: Boolean,
    execute: RootCommand,
    block: suspend (DriverStageIo) -> T,
): T {
    if (!stageDir.startsWith('/') || stageDir.any { it == '\u0000' || it.code < 0x20 }) storageFailure()
    return withContext(Dispatchers.IO) {
        val workDir = try {
            val cache = cacheDir.canonicalFile
            if (!cache.isDirectory || FilesLink.isLink(cacheDir)) storageFailure()
            File(cache, "driver-stage-${UUID.randomUUID()}").apply {
                if (!mkdir()) storageFailure()
            }
        } catch (error: DriverStoreException) {
            throw error
        } catch (error: Exception) {
            throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
        }
        try {
            val source = if (downloaded) copyRootDownload(path, workDir, execute) else localSource(cacheDir, path)
            FileChannel.open(source.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
                val io = AndroidDriverStageIo(channel, workDir, stageDir, execute)
                try {
                    block(io)
                } finally {
                    io.closeOutputs()
                }
            }
        } catch (_: IOException) {
            storageFailure()
        } finally {
            workDir.deleteRecursively()
        }
    }
}

private fun localSource(cacheDir: File, path: String): File {
    val requested = try {
        File(path)
    } catch (_: RuntimeException) {
        storageFailure()
    }
    if (!requested.isAbsolute || FilesLink.isLink(requested)) storageFailure()
    val cache = try { cacheDir.canonicalFile } catch (_: Exception) { storageFailure() }
    val parent = try { requested.parentFile?.canonicalFile } catch (_: Exception) { storageFailure() }
    val file = File(parent ?: storageFailure(), requested.name)
    if (parent != cache && !parent.toPath().startsWith(cache.toPath())) storageFailure()
    if (FilesLink.isLink(file) || !file.isFile) storageFailure()
    return file
}

internal suspend fun copyRootDownload(
    path: String,
    workDir: File,
    execute: RootCommand,
    timeoutMillis: Long = 5 * 60_000L,
    startCopy: (String, File) -> Process = { command, output ->
        ProcessBuilder("su", "-c", command).redirectOutput(output).start()
    },
): File {
    if (!path.startsWith('/') || path.any { it.isISOControl() }) storageFailure()
    val quoted = shellQuote(path)
    val stat = "test -f $quoted && test ! -L $quoted && stat -c '%s' -- $quoted"
    val before = execute(stat)
    if (before.errno != 0) storageFailure()
    val size = before.stdout.trim().toLongOrNull() ?: storageFailure()
    if (size !in 1..DriverSources.MAX_ARCHIVE_BYTES) invalidZip()
    val output = File(workDir, "download.zip")
    if (!output.createNewFile()) storageFailure()
    try {
        // Keep the ZIP binary. Bound the root read even if the file grows after stat.
        val child = startCopy("head -c $size -- $quoted", output)
        try {
            withTimeoutOrNull(timeoutMillis) {
                while (child.isAlive) {
                    if (output.length() > size) throw IOException()
                    delay(20)
                }
            } ?: throw IOException()
            if (child.exitValue() != 0 || output.length() != size) throw IOException()
        } finally {
            if (child.isAlive) child.destroyForcibly().waitFor()
            child.inputStream.close()
            child.outputStream.close()
            child.errorStream.close()
        }
        val after = execute(stat)
        if (after.errno != 0 || after.stdout.trim().toLongOrNull() != size) throw IOException()
        return output
    } catch (error: CancellationException) {
        output.delete()
        throw error
    } catch (_: Exception) {
        output.delete()
        throw DriverStoreException(DriverArchiveError.TRANSFER_FAILED)
    }
}

private class AndroidDriverStageIo(
    private val channel: FileChannel,
    private val workDir: File,
    private val stageDir: String,
    private val execute: RootCommand,
) : DriverStageIo {
    override val size: Long = channel.size().also {
        if (it !in 1..DriverSources.MAX_ARCHIVE_BYTES) invalidZip()
    }
    private val outputs = linkedMapOf<String, CacheOutput>()

    fun closeOutputs() {
        for (output in outputs.values) {
            try {
                output.close()
            } catch (_: DriverStoreException) {
                // An earlier failure interrupted staging. Still close the remaining outputs.
            }
        }
    }

    override suspend fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset > size || length.toLong() > size - offset) {
            invalidZip()
        }
        val result = ByteArray(length)
        val buffer = ByteBuffer.wrap(result)
        var position = offset
        while (buffer.hasRemaining()) {
            currentCoroutineContext().ensureActive()
            val count = try { channel.read(buffer, position) } catch (_: IOException) { storageFailure() }
            if (count <= 0) storageFailure()
            position += count
        }
        return result
    }

    override suspend fun inflate(offset: Long, compressedSize: Long, emit: suspend (ByteArray) -> Unit) {
        if (offset < 0 || compressedSize < 0 || offset > size || compressedSize > size - offset) invalidZip()
        val inflater = Inflater(true)
        val output = ByteArray(ZIP_BUFFER_SIZE)
        var position = offset
        val end = offset + compressedSize
        try {
            while (!inflater.finished()) {
                currentCoroutineContext().ensureActive()
                if (inflater.needsInput()) {
                    if (position >= end) invalidZip()
                    val count = minOf(ZIP_BUFFER_SIZE.toLong(), end - position).toInt()
                    val chunk = read(position, count)
                    position += count
                    inflater.setInput(chunk)
                }
                val count = try { inflater.inflate(output) } catch (_: DataFormatException) { invalidZip() }
                if (count > 0) emit(output.copyOf(count))
                else if (inflater.needsDictionary() || (!inflater.needsInput() && !inflater.finished())) invalidZip()
            }
            if (position != end || inflater.remaining != 0) invalidZip()
        } finally {
            inflater.end()
        }
    }

    override suspend fun openFile(name: String): DriverStageOutput {
        if (!safeName(name) || outputs.containsKey(name)) invalidZip()
        val file = File(workDir, "out-${outputs.size}")
        val output = try { CacheOutput(file) } catch (_: Exception) { storageFailure() }
        outputs[name] = output
        return output
    }

    override suspend fun finish(files: List<String>) {
        if (files.isEmpty() || files.distinct().size != files.size || files.any { !safeName(it) } ||
            files.any { outputs[it]?.closed != true } || outputs.keys != files.toSet()) invalidZip()
        val dir = shellQuote(stageDir)
        // Pass each pathname just once so a full set of long library names fits in one su argument.
        val copyFile = "copy_driver_file() { test -f \"$1\" && test ! -L \"$1\" && " +
            "test ! -e \"$2\" && test ! -L \"$2\" && cat -- \"$1\" > \"$2\" && " +
            "chmod 0644 \"$2\" && chown 0:0 \"$2\" && test -f \"$2\" && test ! -L \"$2\" && " +
            "test \"\$(stat -c '%s' -- \"$2\")\" -eq \"$3\"; }"
        val operations = files.joinToString(" && ") { name ->
            val source = outputs.getValue(name).file
            val target = shellQuote("$stageDir/$name")
            "copy_driver_file " + shellQuote(source.path) + " $target " + source.length()
        }
        val result = execute("(set -C; $copyFile; test -d $dir && test ! -L $dir && $operations)")
        if (result.errno != 0) storageFailure()
    }

    private inner class CacheOutput(val file: File) : DriverStageOutput {
        private val output = try {
            java.nio.file.Files.newOutputStream(
                file.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS,
            )
        } catch (_: Exception) { storageFailure() }
        var closed = false
            private set

        override suspend fun write(bytes: ByteArray) {
            if (closed) storageFailure()
            try { output.write(bytes) } catch (_: IOException) { storageFailure() }
        }

        override fun close() {
            if (closed) return
            closed = true
            try { output.close() } catch (_: IOException) { storageFailure() }
        }
    }
}

private fun safeName(name: String): Boolean = name.isNotEmpty() && name != "." && name != ".." &&
    name.none { it == '/' || it == '\\' || it == '\u0000' || it.code < 0x20 }

// Single-quote escaping can quadruple a filename and overflow the 128 KiB su -c argument
// on 4 KiB page devices. Double quotes bound expansion to two bytes per ASCII character.
private fun shellQuote(value: String): String = buildString {
    append('"')
    for (ch in value) {
        if (ch == '"' || ch == '\\' || ch == '$' || ch == '`') append('\\')
        append(ch)
    }
    append('"')
}

private object FilesLink {
    fun isLink(file: File): Boolean = try { java.nio.file.Files.isSymbolicLink(file.toPath()) } catch (_: Exception) { true }
}

private fun storageFailure(): Nothing = throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
private fun invalidZip(): Nothing = throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
