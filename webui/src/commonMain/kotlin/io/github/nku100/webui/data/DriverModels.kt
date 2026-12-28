package io.github.nku100.webui.data

import kotlinx.serialization.Serializable

@Serializable
enum class DriverImportSourceKind {
    UNKNOWN,
    LOCAL_ZIP,
    ONLINE_RELEASE,
}

@Serializable
data class DriverImportSource(
    val kind: DriverImportSourceKind = DriverImportSourceKind.UNKNOWN,
    val repository: String = "",
    val releaseTag: String = "",
    val fileName: String = "",
)

fun DriverImportSource.sanitized(): DriverImportSource = when (kind) {
    DriverImportSourceKind.UNKNOWN -> DriverImportSource()
    DriverImportSourceKind.LOCAL_ZIP -> {
        val safeName = fileName.substringAfterLast('/').dropLastWhile { it.isWhitespace() }.trim()
            .filterNot { it == '\u0000' || it.isISOControl() }
            .take(256)
        if (safeName.isEmpty()) DriverImportSource() else copy(fileName = safeName)
    }
    DriverImportSourceKind.ONLINE_RELEASE -> {
        val normalizedRepository = DriverSources.normalize(repository)
        if (normalizedRepository == null) {
            DriverImportSource()
        } else {
            val safeTag = releaseTag.trim()
                .filterNot { it == '\u0000' || it.isISOControl() }
                .take(256)
            copy(repository = normalizedRepository, releaseTag = safeTag, fileName = "")
        }
    }
}

/** Metadata for an imported GPU driver. */
data class DriverInfo(
    val driverId: String,
    val name: String,
    val libraryName: String,
    val abi: String,
    val importedAtEpochMillis: Long = 0,
    val archiveSha256: String = "",
    val source: DriverImportSource = DriverImportSource(),
)

/** ZIP entry information needed to validate an archive without extracting it. */
data class DriverFileInfo(
    val path: String,
    val isRegularFile: Boolean,
    val isSymbolicLink: Boolean = false,
)

data class DriverDirectory(val path: String, val entries: List<DriverPathEntry>)

data class DriverPathEntry(val name: String, val isDirectory: Boolean)

data class DriverDownloadProgress(val downloadedBytes: Long, val totalBytes: Long)

enum class DriverPathError { INVALID_PATH, ACCESS_DENIED, STORAGE_ERROR }

class DriverPathException(val error: DriverPathError) : Exception(error.name)

data class DriverStagedImport(
    val archiveSha256: String,
    val entries: List<DriverFileInfo>,
    val metaJson: Map<String, String>,
    val fileHashes: Map<String, String>,
    val stageName: String,
)

/** Result of validating a driver archive. */
sealed interface DriverImportResult {
    data class Accepted(val driver: DriverInfo) : DriverImportResult
    data class Rejected(val error: DriverArchiveError) : DriverImportResult
}

enum class DriverArchiveError {
    CANCELLED,
    INVALID_ZIP,
    TRANSFER_FAILED,
    STORAGE_ERROR,
    INVALID_ARCHIVE_HASH,
    INVALID_ENTRY_PATH,
    SYMBOLIC_LINK,
    MISSING_META_JSON,
    INVALID_META_JSON_ENTRY,
    MISSING_LIBRARY_NAME,
    DUPLICATE_LIBRARY_NAME,
    LIBRARY_OUTSIDE_ROOT,
    LIBRARY_NOT_FOUND,
    LIBRARY_NAME_MISMATCH,
    UNSUPPORTED_ABI,
}
