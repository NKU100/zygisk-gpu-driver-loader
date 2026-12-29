package io.github.nku100.webui.data

/** Only a completed, closed, size-checked snapshot is exposed to the importer. */
internal expect suspend fun withDriverDownload(
    asset: DriverReleaseAsset,
    key: String,
    consume: suspend (String) -> DriverImportResult,
): DriverImportResult

internal expect suspend fun recoverDriverDownloads()
