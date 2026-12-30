package io.github.nku100.webui.platform

import androidx.compose.runtime.Composable
import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverImportResult

internal typealias DriverZipReadProgress = (fileName: String, copied: Long, total: Long?) -> Unit
internal typealias DriverZipImporter = suspend (path: String, fileName: String) -> DriverImportResult

/** Copy only after the controller accepts the selection. The path is valid for the duration of the import. */
internal fun interface PickedDriverZip {
    suspend fun importWith(onReading: DriverZipReadProgress, importZip: DriverZipImporter): DriverImportResult
}

internal val unavailableDriverZip = PickedDriverZip { _, _ ->
    DriverImportResult.Rejected(DriverArchiveError.STORAGE_ERROR)
}

/** Launches the system picker. Cancelling it does not enqueue an import. */
@Composable
internal expect fun rememberDriverZipPicker(onPicked: (PickedDriverZip) -> Unit): () -> Unit
