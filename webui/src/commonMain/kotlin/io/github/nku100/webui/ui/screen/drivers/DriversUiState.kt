package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.runtime.Immutable
import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverImportPhase
import io.github.nku100.webui.data.DriverImportProgress
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverReleaseAsset
import io.github.nku100.webui.data.DriverSources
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
    val onDelete: (String, Boolean) -> Unit = { _, _ -> },
    val onRefresh: () -> Unit = {},
    val onDismissNotice: (DriverNotice) -> Unit = {},
    val onUpdateSortConfig: (DriverSortConfig) -> Unit = {},
    val onAddRepository: suspend (String) -> Boolean = { false },
    val onAddDefaultRepositories: suspend (List<String>) -> Boolean = { false },
    val onRemoveRepositories: suspend (List<String>) -> Boolean = { false },
    val onClearSourceError: () -> Unit = {},
    val onDownloadAsset: (DriverReleaseAsset) -> Unit = {},
    val onCancelDownload: () -> Unit = {},
    val onDismissImport: () -> Unit = {},
)

@Immutable
data class DriverImportUiState(
    val fileName: String,
    val progress: DriverImportProgress,
    val asset: DriverReleaseAsset? = null,
    val driver: DriverInfo? = null,
    val error: DriverArchiveError? = null,
) {
    val isFinished: Boolean get() = driver != null || error != null
    val canCancel: Boolean get() =
        asset != null && progress.phase == DriverImportPhase.DOWNLOADING && !isFinished
}

// Identical failures from different attempts must have distinct lifetimes.
sealed interface DriverNotice {
    class RefreshFailed : DriverNotice
    class DeleteFailed(val result: DriverDeleteResult, val resetCount: Int) : DriverNotice
}

@Immutable
data class DriversUiState(
    val drivers: List<DriverInfo> = emptyList(),
    val sortConfig: DriverSortConfig = DriverSortConfig(),
    val isBusy: Boolean = false,
    val isRefreshing: Boolean = false,
    val notice: DriverNotice? = null,
    val listStatus: DriverListStatus = DriverListStatus.LOADING,
    val importDialog: DriverImportUiState? = null,
    val repositories: List<String> = DriverSources.defaults,
    val sourceActionError: DriverSourceActionError? = null,
) {
    val showEmptyState: Boolean get() = listStatus == DriverListStatus.FRESH && drivers.isEmpty()
    val installedDriverCount: Int?
        get() = when (listStatus) {
            DriverListStatus.FRESH, DriverListStatus.REFRESHING -> drivers.size
            else -> null
        }
    val canRetryList: Boolean get() = listStatus == DriverListStatus.UNAVAILABLE || listStatus == DriverListStatus.STALE

    fun isBound(driverId: String, config: ModuleConfig): Boolean =
        config.packageSettings.values.any { it.driverId == driverId }

    fun afterImportFailure(error: DriverArchiveError): DriversUiState =
        copy(importDialog = importDialog?.copy(error = error, driver = null))

    fun withVerifiedList(installed: List<DriverInfo>): DriversUiState =
        copy(drivers = installed, listStatus = DriverListStatus.FRESH, notice = notice as? DriverNotice.DeleteFailed)

    fun afterListFailure(): DriversUiState = copy(
        listStatus = if (listStatus == DriverListStatus.LOADING || listStatus == DriverListStatus.UNAVAILABLE)
            DriverListStatus.UNAVAILABLE else DriverListStatus.STALE,
        notice = if (drivers.isNotEmpty()) DriverNotice.RefreshFailed() else null,
    )

    fun afterSuccessfulImport(driver: DriverInfo): DriversUiState = copy(
        drivers = drivers.filterNot { it.driverId == driver.driverId } + driver,
        listStatus = DriverListStatus.REFRESHING,
        importDialog = importDialog?.copy(driver = driver, error = null),
    )

    fun afterSuccessfulDelete(driverId: String): DriversUiState = copy(
        drivers = drivers.filterNot { it.driverId == driverId },
        listStatus = DriverListStatus.REFRESHING,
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
