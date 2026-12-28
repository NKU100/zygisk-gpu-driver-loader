package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.runtime.Immutable
import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverDirectory
import io.github.nku100.webui.data.DriverPathEntry
import io.github.nku100.webui.data.DriverRelease
import io.github.nku100.webui.data.DriverReleaseAsset
import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.data.DriverPathError
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.data.PackageSettings
import io.github.nku100.webui.data.withPackageSettings

enum class DriverListStatus { LOADING, REFRESHING, FRESH, UNAVAILABLE, STALE }

enum class DriverSourceActionError { INVALID_REPOSITORY, REPOSITORY_EXISTS, SAVE_FAILED }

enum class DriverSortType { IMPORTED_AT, NAME, BOUND_APPS }

@Immutable
data class DriverSortConfig(
    val sortType: DriverSortType = DriverSortType.IMPORTED_AT,
    val reversed: Boolean = false,
) {
    fun withType(type: DriverSortType): DriverSortConfig = copy(sortType = type)
    fun toggleReversed(): DriverSortConfig = copy(reversed = !reversed)
}

data class DriversActions(
    val onOpenRepositories: () -> Unit = {},
    val onOpenDriverApps: (String) -> Unit = {},
    val onOpenZipPicker: () -> Unit = {},
    val onBrowseZipDirectory: (String) -> Unit = {},
    val onSelectZip: (DriverPathEntry) -> Unit = {},
    val onRetryZipDirectory: () -> Unit = {},
    val onCancelZipPicker: () -> Unit = {},
    val onImportSelectedZip: () -> Unit = {},
    val onDelete: (String, Boolean) -> Unit = { _, _ -> },
    val onRetryList: () -> Unit = {},
    val onUpdateSortConfig: (DriverSortConfig) -> Unit = {},
    val onAddRepository: suspend (String) -> Boolean = { false },
    val onAddDefaultRepositories: suspend () -> Boolean = { false },
    val onRemoveRepository: suspend (String) -> Boolean = { false },
    val onClearSourceError: () -> Unit = {},
    val onToggleRepository: (String) -> Unit = {},
    val onRetryRepository: (String) -> Unit = {},
    val onDownloadAsset: (DriverReleaseAsset) -> Unit = {},
    val onCancelDownload: () -> Unit = {},
    val onDismissDownload: () -> Unit = {},
)

@Immutable
data class DriverRepositoryReleases(
    val releases: List<DriverRelease> = emptyList(),
    val isLoading: Boolean = false,
    val hasLoaded: Boolean = false,
    val hasError: Boolean = false,
)

@Immutable
data class DriverDownloadUiState(
    val asset: DriverReleaseAsset,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = asset.sizeBytes,
    val isImporting: Boolean = false,
    val error: DriverArchiveError? = null,
)

@Immutable
data class DriverZipPickerState(
    val isOpen: Boolean = false,
    val path: String = DOWNLOADS_PATH,
    val entries: List<DriverPathEntry> = emptyList(),
    val isLoading: Boolean = false,
    val error: DriverPathError? = null,
    val selectedFileName: String? = null,
) {
    val isAtStorageRoot: Boolean get() = path == STORAGE_ROOT
    val selectedZipPath: String? get() = selectedFileName?.let { "$path/$it" }

    fun breadcrumbPaths(): List<String> {
        if (!isSafeDirectoryPath(path)) return listOf(STORAGE_ROOT)
        val segments = path.removePrefix(STORAGE_ROOT).split('/').filter(String::isNotEmpty)
        val paths = mutableListOf(STORAGE_ROOT)
        var current = STORAGE_ROOT
        segments.forEach { segment ->
            current = "$current/$segment"
            paths += current
        }
        return paths
    }

    fun open(): DriverZipPickerState = copy(
        isOpen = true,
        path = DOWNLOADS_PATH,
        entries = emptyList(),
        isLoading = true,
        error = null,
        selectedFileName = null,
    )

    fun loading(nextPath: String): DriverZipPickerState = if (isSafeDirectoryPath(nextPath)) copy(
        path = nextPath,
        entries = emptyList(),
        isLoading = true,
        error = null,
        selectedFileName = null,
    ) else failed(DriverPathError.INVALID_PATH)

    fun loaded(directory: DriverDirectory): DriverZipPickerState = if (directory.path == path) copy(
        entries = directory.entries,
        isLoading = false,
        error = null,
    ) else failed(DriverPathError.STORAGE_ERROR)

    fun failed(pathError: DriverPathError): DriverZipPickerState = copy(
        entries = emptyList(),
        isLoading = false,
        error = pathError,
        selectedFileName = null,
    )

    fun select(entry: DriverPathEntry): DriverZipPickerState = if (
        !entry.isDirectory && entries.contains(entry) && entry.name.endsWith(".zip", ignoreCase = true)
    ) copy(selectedFileName = entry.name) else this

    fun childPath(entry: DriverPathEntry): String? = if (
        entry.isDirectory && entries.contains(entry) && isSafePathSegment(entry.name)
    ) "$path/${entry.name}" else null

    fun parentPath(): String? {
        if (!isSafeDirectoryPath(path) || isAtStorageRoot) return null
        return path.substringBeforeLast('/').takeIf { it.isNotEmpty() }
    }

    fun close(): DriverZipPickerState = DriverZipPickerState()

    private fun isSafeDirectoryPath(candidate: String): Boolean =
        (candidate == STORAGE_ROOT || candidate.startsWith("$STORAGE_ROOT/")) &&
            '\\' !in candidate && '\u0000' !in candidate &&
            candidate.removePrefix("$STORAGE_ROOT").split('/').all { it.isEmpty() || it != "." && it != ".." }

    private fun isSafePathSegment(segment: String): Boolean =
        segment.isNotEmpty() && segment != "." && segment != ".." && '/' !in segment &&
            '\\' !in segment && '\u0000' !in segment

    companion object {
        const val STORAGE_ROOT = "/storage/emulated/0"
        const val DOWNLOADS_PATH = "$STORAGE_ROOT/Download"
    }
}

@Immutable
data class DriversUiState(
    val drivers: List<DriverInfo> = emptyList(),
    val sortConfig: DriverSortConfig = DriverSortConfig(),
    val isBusy: Boolean = false,
    val listStatus: DriverListStatus = DriverListStatus.LOADING,
    val importError: DriverArchiveError? = null,
    val importedDriver: DriverInfo? = null,
    val deleteError: DriverDeleteResult? = null,
    val deleteResetCount: Int = 0,
    val zipPicker: DriverZipPickerState = DriverZipPickerState(),
    val repositories: List<String> = DriverSources.defaults,
    val expandedRepository: String? = null,
    val repositoryReleases: Map<String, DriverRepositoryReleases> = emptyMap(),
    val sourceActionError: DriverSourceActionError? = null,
    val download: DriverDownloadUiState? = null,
) {
    val showEmptyState: Boolean get() = listStatus == DriverListStatus.FRESH && drivers.isEmpty()
    val canRetryList: Boolean get() = listStatus == DriverListStatus.UNAVAILABLE || listStatus == DriverListStatus.STALE

    fun isBound(driverId: String, config: ModuleConfig): Boolean =
        config.packageSettings.values.any { it.driverId == driverId }

    fun afterImportFailure(error: DriverArchiveError): DriversUiState = copy(importError = error, importedDriver = null)

    fun withVerifiedList(installed: List<DriverInfo>): DriversUiState =
        copy(drivers = installed, listStatus = DriverListStatus.FRESH)

    fun afterListFailure(): DriversUiState = copy(
        listStatus = if (listStatus == DriverListStatus.LOADING || listStatus == DriverListStatus.UNAVAILABLE)
            DriverListStatus.UNAVAILABLE else DriverListStatus.STALE,
    )

    fun afterSuccessfulImport(driver: DriverInfo): DriversUiState = copy(
        drivers = drivers.filterNot { it.driverId == driver.driverId } + driver,
        listStatus = DriverListStatus.REFRESHING,
        importError = null,
        importedDriver = driver,
    )

    fun afterSuccessfulDelete(driverId: String): DriversUiState = copy(
        drivers = drivers.filterNot { it.driverId == driverId },
        listStatus = DriverListStatus.REFRESHING,
        deleteError = null,
        deleteResetCount = 0,
    )
}

internal data class DriverAppCounts(val enabled: Int = 0, val configured: Int = 0) {
    val total: Int get() = enabled + configured
}

internal fun ModuleConfig.driverAppCounts(
    installedPackageNames: Set<String>,
): Map<String, DriverAppCounts> = buildMap {
    if (installedPackageNames.isEmpty()) return@buildMap
    val targets = targetPackages.toSet()
    for ((packageName, settings) in packageSettings) {
        val id = settings.driverId
        if (id.isEmpty() || packageName !in installedPackageNames) continue
        val counts = get(id) ?: DriverAppCounts()
        this[id] = if (packageName in targets) {
            counts.copy(enabled = counts.enabled + 1)
        } else {
            counts.copy(configured = counts.configured + 1)
        }
    }
}

internal fun sortDrivers(
    drivers: List<DriverInfo>,
    bindingCounts: Map<String, DriverAppCounts>,
    sortConfig: DriverSortConfig = DriverSortConfig(),
): List<DriverInfo> {
    val comparator = when (sortConfig.sortType) {
        DriverSortType.IMPORTED_AT -> compareByDescending<DriverInfo> { it.importedAtEpochMillis }
            .thenBy { it.name.lowercase() }
            .thenBy { it.driverId }
        DriverSortType.NAME -> compareBy<DriverInfo> { it.name.lowercase() }
            .thenBy { it.libraryName.lowercase() }
            .thenBy { it.driverId }
        DriverSortType.BOUND_APPS -> compareByDescending<DriverInfo> { bindingCounts[it.driverId]?.total ?: 0 }
            .thenByDescending { it.importedAtEpochMillis }
            .thenBy { it.name.lowercase() }
            .thenBy { it.driverId }
    }
    val ordered = if (sortConfig.reversed) comparator.reversed() else comparator
    return drivers.sortedWith(ordered)
}

fun ModuleConfig.withPackageDriver(
    packageName: String,
    driverId: String,
    installedDrivers: List<DriverInfo>,
): ModuleConfig? {
    if (driverId.isNotEmpty() && installedDrivers.none { it.driverId == driverId }) return null
    val settings = packageSettings[packageName] ?: PackageSettings()
    return withPackageSettings(packageName, settings.copy(driverId = driverId))
}
