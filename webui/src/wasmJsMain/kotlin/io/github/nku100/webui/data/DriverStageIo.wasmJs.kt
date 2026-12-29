package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.platform.WebViewIoScheduler
import io.github.nku100.webui.platform.requireKsuBridge
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.await
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.encoding.Base64
import kotlin.js.Promise

internal actual typealias ArchiveSha256 = Sha256

@JsFun("""
(bridge, path, root, downloaded) => {
    const file = bridge.io.File(path);
    const prefix = root + '/';
    const name = path.startsWith(prefix) ? path.slice(prefix.length) : '';
    const pattern = downloaded ? /^\.transfer-[0-9a-f]{32}\/driver\.zip$/ : /^\.pick-[0-9a-f]{1,64}\.zip$/;
    if (!pattern.test(name) || !file.isFile() || file.isSymlink() ||
        file.getCanonicalPath() !== path) return null;
    const raf = bridge.randomAccessFile || (bridge.randomAccessFile = bridge.io.RandomAccessFile());
    const id = raf.open(path, 'r');
    if (!id) return null;
    try {
        return { id, size: Number(raf.length(id)) };
    } catch (error) {
        raf.close(id);
        throw error;
    }
}
""")
private external fun openArchiveJs(bridge: JsAny, path: String, root: String, downloaded: Boolean): JsAny?

@JsFun("value => value.id")
private external fun archiveIdJs(value: JsAny): String

@JsFun("value => value.size")
private external fun archiveSizeJs(value: JsAny): Double

@JsFun("""(bridge, id, offset, length) => {
    const raf = bridge.randomAccessFile || (bridge.randomAccessFile = bridge.io.RandomAccessFile());
    if (!raf.seek(id, offset)) throw new Error('ZIP seek failed');
    return raf.readBytes(id, length);
}""")
private external fun readArchiveJs(bridge: JsAny, id: String, offset: Double, length: Int): String

@JsFun("""(bridge, id) => {
    const raf = bridge.randomAccessFile || (bridge.randomAccessFile = bridge.io.RandomAccessFile());
    return raf.close(id);
}""")
private external fun closeArchiveJs(bridge: JsAny, id: String): Boolean

@JsFun("""
(bridge, id, offset, length) => {
    const raf = bridge.randomAccessFile || (bridge.randomAccessFile = bridge.io.RandomAccessFile());
    let position = 0;
    let readFailed = false;
    const source = new ReadableStream({
        pull(controller) {
            if (position === length) return controller.close();
            const wanted = Math.min(262144, length - position);
            let copied = 0;
            const chunk = new Uint8Array(wanted);
            try {
                if (!raf.seek(id, offset + position)) throw new Error('ZIP seek failed');
                while (copied < wanted) {
                    const encoded = raf.readBytes(id, wanted - copied);
                    if (!encoded) throw new Error('Short ZIP read');
                    const data = Uint8Array.fromBase64 ? Uint8Array.fromBase64(encoded) : atob(encoded);
                    if (data.length === 0 || data.length > wanted - copied) throw new Error('Invalid ZIP read');
                    if (typeof data === 'string') {
                        for (let i = 0; i < data.length; i++) chunk[copied + i] = data.charCodeAt(i);
                    } else chunk.set(data, copied);
                    copied += data.length;
                }
            } catch (error) {
                readFailed = true;
                throw error;
            }
            position += copied;
            controller.enqueue(chunk);
        }
    }, { highWaterMark: 0 });
    const reader = source.pipeThrough(new DecompressionStream('deflate-raw')).getReader();
    return { reader, getPosition: () => position, readFailed: () => readFailed, length };
}
""")
private external fun openInflaterJs(bridge: JsAny, id: String, offset: Double, length: Double): JsAny

@JsFun("""
state => state.reader.read().then(({done, value}) => {
    if (done) return null;
    if (value.toBase64) return value.toBase64();
    let binary = '';
    for (let i = 0; i < value.length; i += 8192) {
        binary += String.fromCharCode(...value.subarray(i, i + 8192));
    }
    return btoa(binary);
})
""")
private external fun nextInflaterChunkJs(state: JsAny): Promise<JsString?>

@JsFun("state => state.readFailed()")
private external fun inflaterReadFailedJs(state: JsAny): Boolean

@JsFun("state => state.getPosition() === state.length")
private external fun inflaterConsumedAllJs(state: JsAny): Boolean

@JsFun("(state, reason) => state.reader.cancel(reason).catch(() => {}).finally(() => state.reader.releaseLock())")
private external fun cancelInflaterJs(state: JsAny, reason: String): Promise<JsAny?>

@JsFun("state => state.reader.releaseLock()")
private external fun releaseInflaterJs(state: JsAny)

@JsFun("""(bridge, path) => {
    const file = bridge.io.File(path);
    if (file.exists() || !file.createNewFile() || file.isSymlink() || !file.isFile()) return null;
    const output = bridge.fileOutputStream || (bridge.fileOutputStream = bridge.io.FileOutputStream());
    const id = output.open(path, false);
    if (!id) { file.delete(); return null; }
    return id;
}""")
private external fun openStageOutputJs(bridge: JsAny, path: String): String?

@JsFun("""(bridge, id, bytes) => {
    const output = bridge.fileOutputStream || (bridge.fileOutputStream = bridge.io.FileOutputStream());
    return output.write(id, bytes);
}""")
private external fun writeStageOutputJs(bridge: JsAny, id: String, bytes: JsString): Boolean

@JsFun("""(bridge, id) => {
    const output = bridge.fileOutputStream || (bridge.fileOutputStream = bridge.io.FileOutputStream());
    return output.close(id);
}""")
private external fun closeStageOutputJs(bridge: JsAny, id: String): Boolean

@JsFun("""(bridge, path) => {
    const file = bridge.io.File(path);
    return file.isDirectory() && !file.isSymlink() && file.getCanonicalPath() === path;
}""")
private external fun isStageDirectoryJs(bridge: JsAny, path: String): Boolean

internal actual suspend fun <T> withDriverStageIo(
    path: String,
    stageDir: String,
    downloaded: Boolean,
    execute: RootCommand,
    block: suspend (DriverStageIo) -> T,
): T {
    val root = "/data/adb/${ModuleInfo.MODULE_ID}/drivers"
    val bridge = requireKsuBridge()
    val stageName = stageDir.removePrefix("$root/")
    if (!stageName.matches(Regex("\\.stage-[0-9a-f]{1,64}")) ||
        !isStageDirectoryJs(bridge, stageDir)) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
    val archive = openArchiveJs(bridge, path, if (downloaded) root else root.substringBeforeLast('/'), downloaded)
        ?: throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
    val inputId = archiveIdJs(archive)
    val size = archiveSizeJs(archive).toLong()
    val outputs = linkedMapOf<String, StageOutput>()
    val current = InflatedChunk()
    val io = object : DriverStageIo {
        override val size: Long = size
        private val scheduler = WebViewIoScheduler()

        override suspend fun archiveSha256(): String {
            // The picker/download owns this closed file. Hash it in place, without a second
            // Base64 transfer of the whole archive over the synchronous KernelSU bridge.
            val result = execute("sha256sum " + quoteDriverArgument(path))
            val hash = result.stdout.substringBefore(' ').lowercase()
            if (result.errno != 0 || !Regex("[0-9a-f]{64}").matches(hash)) {
                throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
            }
            return hash
        }

        override suspend fun read(offset: Long, length: Int): ByteArray {
            if (offset < 0 || length < 0 || offset > size - length.toLong() || length > DRIVER_ZIP_CHUNK_BYTES) {
                throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
            }
            if (length == 0) return ByteArray(0)
            scheduler.yieldIfNeeded()
            var result: ByteArray? = null
            var copied = 0
            while (copied < length) {
                val requested = length - copied
                val bytes = try {
                    Base64.decode(readArchiveJs(bridge, inputId, (offset + copied).toDouble(), requested))
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
                }
                if (bytes.isEmpty() || bytes.size > requested) {
                    throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
                }
                if (bytes.size == length) return bytes
                if (result == null) result = ByteArray(length)
                bytes.copyInto(result, copied)
                copied += bytes.size
            }
            return checkNotNull(result)
        }

        override suspend fun inflate(
            offset: Long,
            compressedSize: Long,
            emit: suspend (ByteArray) -> Unit,
        ) {
            if (offset < 0 || compressedSize < 0 || offset > size - compressedSize ||
                compressedSize > size) throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
            val state = try {
                openInflaterJs(bridge, inputId, offset.toDouble(), compressedSize.toDouble())
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
            }
            var completed = false
            try {
                while (true) {
                    val encoded = try {
                        nextInflaterChunkJs(state).await<JsString?>()
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        if (inflaterReadFailedJs(state)) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
                        throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
                    } ?: break
                    val chunk = Base64.decode(encoded.toString())
                    if (chunk.size <= DRIVER_ZIP_CHUNK_BYTES) {
                        current.emit(chunk, encoded, emit)
                        scheduler.yieldIfNeeded()
                    } else {
                        for (position in chunk.indices step DRIVER_ZIP_CHUNK_BYTES) {
                            emit(chunk.copyOfRange(position, minOf(position + DRIVER_ZIP_CHUNK_BYTES, chunk.size)))
                            scheduler.yieldIfNeeded()
                        }
                    }
                }
                if (!inflaterConsumedAllJs(state)) throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
                completed = true
            } finally {
                if (completed) releaseInflaterJs(state)
                else withContext(NonCancellable) {
                    cancelInflaterJs(state, "driver staging stopped").await<JsAny?>()
                }
            }
        }

        override suspend fun openFile(name: String): DriverStageOutput {
            if (name.isEmpty() || name == "." || name == ".." || name.any {
                    it == '/' || it == '\\' || it.code < 0x20 || it.code == 0x7f
                }) throw DriverStoreException(DriverArchiveError.INVALID_ENTRY_PATH)
            if (outputs.containsKey(name)) throw DriverStoreException(DriverArchiveError.INVALID_ENTRY_PATH)
            val outputId = openStageOutputJs(bridge, "$stageDir/$name")
                ?: throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
            return StageOutput(outputId, current).also { outputs[name] = it }
        }

        override suspend fun finish(files: List<String>) {
            if (files.isEmpty() || files.toSet().size != files.size || files.toSet() != outputs.keys ||
                outputs.values.any { !it.closed }) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
            val dir = quoteDriverArgument(stageDir)
            val paths = files.joinToString(" ") { quoteDriverArgument("$stageDir/$it") }
            val command = "(chmod 0700 $dir && chown 0:0 $dir || exit 1; " +
                "for f in $paths; do test -f \"\$f\" && test ! -L \"\$f\" && " +
                "chmod 0644 \"\$f\" && chown 0:0 \"\$f\" || exit 1; done)"
            val result = try {
                execute(command)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
            }
            if (result.errno != 0) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
        }
    }

    val result = try {
        block(io)
    } catch (error: Throwable) {
        try {
            closeArchiveJs(bridge, inputId)
        } catch (closeError: Throwable) {
            error.addSuppressed(closeError)
        }
        if (error is CancellationException || error is DriverStoreException) throw error
        throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
    }
    if (!closeArchiveJs(bridge, inputId)) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
    return result
}

// The staging callback consumes these bytes synchronously and never mutates them.
// Keep the existing bridge payload only for the duration of that callback.
private class InflatedChunk {
    private var bytes: ByteArray? = null
    private var base64: JsString? = null

    suspend fun emit(chunk: ByteArray, encoded: JsString, consume: suspend (ByteArray) -> Unit) {
        bytes = chunk
        base64 = encoded
        try {
            consume(chunk)
        } finally {
            bytes = null
            base64 = null
        }
    }

    fun encode(chunk: ByteArray): JsString =
        if (chunk === bytes) checkNotNull(base64) else Base64.encode(chunk).toJsString()
}

private class StageOutput(private val id: String, private val current: InflatedChunk) : DriverStageOutput {
    var closed: Boolean = false
        private set

    override suspend fun write(bytes: ByteArray) {
        if (closed || bytes.size > DRIVER_ZIP_CHUNK_BYTES) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
        if (bytes.isNotEmpty() && !writeStageOutputJs(requireKsuBridge(), id, current.encode(bytes))) {
            throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
        }
    }

    override fun close() {
        if (!closed) {
            closed = true
            if (!closeStageOutputJs(requireKsuBridge(), id)) {
                throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
            }
        }
    }
}

internal fun quoteDriverArgument(value: String): String = "'" + value.replace("'", "'\\''") + "'"
