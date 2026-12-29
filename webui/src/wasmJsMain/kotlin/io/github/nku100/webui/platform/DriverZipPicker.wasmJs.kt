package io.github.nku100.webui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverImportResult
import io.github.nku100.webui.data.DriverSources
import kotlin.js.JsException
import kotlin.js.Promise
import kotlin.random.Random
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.await
import kotlin.time.TimeSource

@Composable
internal actual fun rememberDriverZipPicker(onPicked: (PickedDriverZip) -> Unit): () -> Unit {
    val currentOnPicked = rememberUpdatedState(onPicked)
    val input = remember {
        createZipInput { file, name, size ->
            currentOnPicked.value(PickedDriverZip { onReading, importZip ->
                try {
                    importWebFile(file, name, size.toLong(), onReading, importZip)
                } catch (_: JsException) {
                    DriverImportResult.Rejected(DriverArchiveError.STORAGE_ERROR)
                }
            })
        }
    }
    DisposableEffect(input) {
        onDispose { releaseZipInput(input) }
    }
    return remember(input) {
        { if (!openZipInput(input)) currentOnPicked.value(unavailableDriverZip) }
    }
}

private suspend fun importWebFile(
    file: JsAny,
    name: String,
    size: Long,
    onReading: DriverZipReadProgress,
    importZip: DriverZipImporter,
): DriverImportResult {
    onReading(name, 0L, size)
    if (size !in 1..DriverSources.MAX_ARCHIVE_BYTES) {
        return DriverImportResult.Rejected(DriverArchiveError.INVALID_ZIP)
    }
    val directory = "/data/adb/${ModuleInfo.MODULE_ID}"
    val path = "$directory/.pick-${Random.nextLong().toULong().toString(16)}.zip"
    val bridge = requireKsuBridge()
    if (!createZipFile(bridge, directory, path)) return DriverImportResult.Rejected(DriverArchiveError.STORAGE_ERROR)
    try {
        val reader = zipReader(file)
        val scheduler = WebViewIoScheduler()
        try {
            writeBase64Chunks(WebViewFileOutput, path, afterChunk = {
                onReading(name, writtenBytes(reader).toLong(), size)
                scheduler.yieldIfNeeded()
            }) {
                nextZipChunk(reader).await<JsString?>()?.toString()
            }
        } finally {
            closeZipReader(reader)
        }
        return importZip(path, name)
    } finally {
        // A cleanup error cannot undo a driver already published to the index.
        withContext(NonCancellable) {
            runCatching { PlatformBridge.deleteFile(path) }
        }
    }
}

@JsFun("""
(onPicked) => {
    const input = document.createElement('input');
    input.type = 'file';
    input.accept = '.zip,application/zip,application/x-zip-compressed';
    input.onchange = () => {
        const file = input.files[0];
        input.value = '';
        if (file) onPicked(file, file.name, file.size);
    };
    return input;
}
""")
private external fun createZipInput(onPicked: (JsAny, String, Double) -> Unit): JsAny

@JsFun("(input) => { try { input.click(); return true; } catch (_) { return false; } }")
private external fun openZipInput(input: JsAny): Boolean

@JsFun("(input) => { input.onchange = null; }")
private external fun releaseZipInput(input: JsAny)

@JsFun("""
(bridge, directory, path) => {
    const parent = bridge.io.File(directory);
    return (parent.isDirectory() || parent.mkdirs()) && bridge.io.File(path).createNewFile();
}
""")
private external fun createZipFile(bridge: JsAny, directory: String, path: String): Boolean

// Bound each bridge call independently of the variable-sized chunks returned by File.stream().
@JsFun("""
(file) => {
    const stream = file.stream().getReader();
    const buffer = new Uint8Array(256 * 1024);
    let chunk = new Uint8Array(0);
    let copied = 0;
    function encode(bytes) {
        if (bytes.toBase64) return bytes.toBase64();
        let binary = '';
        for (let i = 0; i < bytes.length; i += 8192) {
            binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
        }
        return btoa(binary);
    }
    return {
        get written() { return copied - chunk.length; },
        async next() {
            let used = 0;
            while (used < buffer.length) {
                if (!chunk.length) {
                    const part = await stream.read();
                    if (part.done) {
                        if (copied !== file.size) throw new Error('Incomplete ZIP');
                        break;
                    }
                    chunk = part.value;
                    copied += chunk.length;
                    if (copied > file.size) throw new Error('Oversized ZIP');
                }
                const count = Math.min(chunk.length, buffer.length - used);
                buffer.set(chunk.subarray(0, count), used);
                used += count;
                chunk = chunk.subarray(count);
            }
            return used ? encode(buffer.subarray(0, used)) : null;
        },
        close() { stream.cancel().catch(() => {}); }
    };
}
""")
private external fun zipReader(file: JsAny): JsAny

@JsFun("(reader) => reader.written")
private external fun writtenBytes(reader: JsAny): Double

@JsFun("(reader) => reader.next()")
private external fun nextZipChunk(reader: JsAny): Promise<JsString?>

@JsFun("(reader) => { reader.close(); }")
private external fun closeZipReader(reader: JsAny)
