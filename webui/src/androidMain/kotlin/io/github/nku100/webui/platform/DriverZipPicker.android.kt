package io.github.nku100.webui.platform

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverImportResult
import io.github.nku100.webui.data.DriverSources
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal actual fun rememberDriverZipPicker(onPicked: (PickedDriverZip) -> Unit): () -> Unit {
    val context = LocalContext.current.applicationContext
    val currentOnPicked = rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        currentOnPicked.value(PickedDriverZip { onReading, importZip ->
            withContext(Dispatchers.IO) {
                val resolver = context.contentResolver
                val (name, size) = resolver.documentMetadata(uri)
                importDocument(context.cacheDir, name, size, { resolver.openInputStream(uri) }, onReading, importZip)
            }
        })
    }
    return remember(launcher) {
        {
            try {
                launcher.launch(arrayOf("application/zip", "application/x-zip-compressed"))
            } catch (_: ActivityNotFoundException) {
                currentOnPicked.value(unavailableDriverZip)
            } catch (_: SecurityException) {
                currentOnPicked.value(unavailableDriverZip)
            }
        }
    }
}

private fun ContentResolver.documentMetadata(uri: Uri): Pair<String, Long?> {
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    query(uri, columns, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val size = cursor.getColumnIndex(OpenableColumns.SIZE)
            return (if (name >= 0) cursor.getString(name).orEmpty() else "") to
                (if (size >= 0 && !cursor.isNull(size)) cursor.getLong(size).takeIf { it >= 0 } else null)
        }
    }
    return "" to null
}

internal suspend fun importDocument(
    cacheDir: File,
    fileName: String,
    size: Long?,
    openStream: () -> InputStream?,
    onReading: DriverZipReadProgress = { _, _, _ -> },
    importZip: DriverZipImporter,
): DriverImportResult {
    onReading(fileName, 0L, size)
    val invalid = DriverImportResult.Rejected(DriverArchiveError.INVALID_ZIP)
    if (size != null && size !in 1..DriverSources.MAX_ARCHIVE_BYTES) return invalid
    val file = File.createTempFile("driver-", ".zip", cacheDir)
    try {
        val input = openStream() ?: return DriverImportResult.Rejected(DriverArchiveError.STORAGE_ERROR)
        var copied = 0L
        input.use {
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    copied += count
                    if (copied > (size ?: DriverSources.MAX_ARCHIVE_BYTES)) return invalid
                    output.write(buffer, 0, count)
                    onReading(fileName, copied, size)
                }
            }
        }
        if (copied == 0L || (size != null && copied != size)) return invalid
        currentCoroutineContext().ensureActive()
        return importZip(file.absolutePath, fileName)
    } finally {
        file.delete()
    }
}
