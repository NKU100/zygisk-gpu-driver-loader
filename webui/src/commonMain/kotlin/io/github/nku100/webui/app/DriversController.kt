package io.github.nku100.webui.app

import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverDeleteOutcome
import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverDirectory
import io.github.nku100.webui.data.DriverDownloadProgress
import io.github.nku100.webui.data.DriverImportResult
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverPathEntry
import io.github.nku100.webui.data.DriverPathError
import io.github.nku100.webui.data.DriverPathException
import io.github.nku100.webui.data.DriverRelease
import io.github.nku100.webui.data.DriverReleaseAsset
import io.github.nku100.webui.data.DriverRepository
import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.platform.awaitNextFrame
import io.github.nku100.webui.ui.screen.drivers.DriverAppsDraft
import io.github.nku100.webui.ui.screen.drivers.DriverDownloadUiState
import io.github.nku100.webui.ui.screen.drivers.DriverListStatus
import io.github.nku100.webui.ui.screen.drivers.DriverRepositoryReleases
import io.github.nku100.webui.ui.screen.drivers.DriverSortConfig
import io.github.nku100.webui.ui.screen.drivers.DriverSourceActionError
import io.github.nku100.webui.ui.screen.drivers.DriverZipPickerState
import io.github.nku100.webui.ui.screen.drivers.DriversUiState
import io.github.nku100.webui.ui.screen.drivers.withPackageDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DriversController(
    private val moduleController: ModuleController,
    private val scope: CoroutineScope,
    private val listInstalled: suspend () -> List<DriverInfo> = DriverRepository::listDrivers,
    private val listDirectory: suspend (String) -> DriverDirectory = DriverRepository::listZipDirectory,
    private val importZip: suspend (String) -> DriverImportResult = DriverRepository::importDriverZip,
    private val deleteInstalled: suspend (String, Boolean) -> DriverDeleteOutcome = DriverRepository::deleteDriver,
    private val downloadAndImport: suspend (
        DriverReleaseAsset,
        (DriverDownloadProgress) -> Unit,
        () -> Unit,
    ) -> DriverImportResult = { asset, onProgress, onImporting ->
        DriverRepository.downloadAndImportDriver(asset, onProgress, onImporting)
    },
    private val fetchReleases: suspend (String) -> List<DriverRelease> = DriverSources::fetchReleases,
) {
    private val _state = MutableStateFlow(DriversUiState())
    val state: StateFlow<DriversUiState> = _state.asStateFlow()

    private var driverDownloadJob: Job? = null

    fun load() {
        launchNow {
            syncRepositories(DriverSources.effective(moduleController.state.value.config.driverRepositories))
            refreshDriverList()
        }
    }

    fun updateFromConfig(config: ModuleConfig) {
        syncRepositories(DriverSources.effective(config.driverRepositories))
    }

    fun updateSortConfig(sortConfig: DriverSortConfig) {
        _state.update { if (it.sortConfig == sortConfig) it else it.copy(sortConfig = sortConfig) }
    }

    fun setPackageDriver(packageName: String, driverId: String) {
        val installed = _state.value.drivers
        moduleController.updateConfig { config ->
            config.withPackageDriver(packageName, driverId, installed) ?: config
        }
    }

    suspend fun saveDriverApps(draft: DriverAppsDraft): Boolean {
        if (_state.value.drivers.none { it.driverId == draft.driverId }) return false
        return try {
            moduleController.updateConfigAndWait(reportFailure = false) { config -> draft.applyTo(config) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    fun openDriverZipPicker(): Job = scope.launch {
        val current = _state.value
        if (current.isBusy) return@launch
        _state.update {
            it.copy(
                importError = null,
                importedDriver = null,
                deleteError = null,
                zipPicker = it.zipPicker.open(),
            )
        }
        readDriverZipDirectory(DriverZipPickerState.DOWNLOADS_PATH)
    }

    fun browseDriverZipDirectory(path: String): Job = scope.launch {
        readDriverZipDirectory(path)
    }

    fun retryDriverZipDirectory(): Job = scope.launch {
        readDriverZipDirectory(_state.value.zipPicker.path)
    }

    fun selectDriverZip(entry: DriverPathEntry) {
        _state.update { it.copy(zipPicker = it.zipPicker.select(entry)) }
    }

    fun closeDriverZipPicker() {
        _state.update { it.copy(zipPicker = it.zipPicker.close()) }
    }

    fun importSelectedDriverZip(): Job = scope.launch {
        val path = _state.value.zipPicker.selectedZipPath ?: return@launch
        closeDriverZipPicker()
        importDriverZip(path)
    }

    private suspend fun readDriverZipDirectory(path: String) {
        val picker = _state.value.zipPicker
        if (!picker.isOpen || _state.value.isBusy) return
        _state.update { it.copy(zipPicker = it.zipPicker.loading(path)) }
        try {
            val directory = listDirectory(path)
            _state.update { it.copy(zipPicker = it.zipPicker.loaded(directory)) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: DriverPathException) {
            _state.update { it.copy(zipPicker = it.zipPicker.failed(error.error)) }
        } catch (_: Exception) {
            _state.update { it.copy(zipPicker = it.zipPicker.failed(DriverPathError.STORAGE_ERROR)) }
        }
    }

    private suspend fun importDriverZip(path: String) {
        val current = _state.value
        if (current.isBusy) return
        _state.update {
            it.copy(
                isBusy = true,
                importError = null,
                importedDriver = null,
                deleteError = null,
            )
        }
        try {
            when (val result = importZip(path)) {
                is DriverImportResult.Accepted -> {
                    _state.update { it.afterSuccessfulImport(result.driver) }
                    refreshDriverList()
                }
                is DriverImportResult.Rejected -> if (result.error != DriverArchiveError.CANCELLED) {
                    _state.update { it.afterImportFailure(result.error) }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _state.update { it.afterImportFailure(DriverArchiveError.STORAGE_ERROR) }
        } finally {
            _state.update { it.copy(isBusy = false) }
        }
    }

    fun deleteDriver(driverId: String, resetBindings: Boolean = false): Job = scope.launch {
        val current = _state.value
        if (current.isBusy || (!resetBindings && current.isBound(driverId, moduleController.state.value.config))) {
            return@launch
        }
        _state.update {
            it.copy(
                isBusy = true,
                importError = null,
                importedDriver = null,
                deleteError = null,
                deleteResetCount = 0,
            )
        }
        try {
            val outcome = moduleController.mutateConfigExternally(
                mutation = { deleteInstalled(driverId, resetBindings) },
                persistedConfig = { it.updatedConfig },
            )
            when (val result = outcome.result) {
                DriverDeleteResult.DELETED -> {
                    _state.update { it.afterSuccessfulDelete(driverId) }
                    refreshDriverList()
                }
                else -> _state.update {
                    it.copy(
                        deleteError = result,
                        deleteResetCount = outcome.resetPackageNames.size,
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _state.update { it.copy(deleteError = DriverDeleteResult.IO_ERROR) }
        } finally {
            _state.update { it.copy(isBusy = false) }
        }
    }

    suspend fun addDriverRepository(value: String): Boolean {
        val normalized = DriverSources.normalize(value)
        if (normalized == null) {
            _state.update { it.copy(sourceActionError = DriverSourceActionError.INVALID_REPOSITORY) }
            return false
        }
        val repositories = DriverSources.effective(moduleController.state.value.config.driverRepositories)
        if (repositories.any { DriverSources.identity(it) == DriverSources.identity(normalized) }) {
            _state.update { it.copy(sourceActionError = DriverSourceActionError.REPOSITORY_EXISTS) }
            return false
        }
        return saveDriverRepositories(DriverSources.add(repositories, normalized))
    }

    suspend fun addDefaultDriverRepositories(): Boolean {
        val repositories = DriverSources.addDefaults(
            DriverSources.effective(moduleController.state.value.config.driverRepositories),
        )
        return saveDriverRepositories(repositories)
    }

    suspend fun removeDriverRepository(repository: String): Boolean {
        val repositories = DriverSources.remove(
            DriverSources.effective(moduleController.state.value.config.driverRepositories),
            repository,
        )
        return saveDriverRepositories(repositories)
    }

    private suspend fun saveDriverRepositories(repositories: List<String>): Boolean {
        return try {
            val saved = moduleController.updateConfigAndWait {
                it.copy(driverRepositories = repositories)
            }
            if (!saved) {
                _state.update { it.copy(sourceActionError = DriverSourceActionError.SAVE_FAILED) }
                return false
            }
            syncRepositories(repositories)
            _state.update { it.copy(sourceActionError = null) }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _state.update { it.copy(sourceActionError = DriverSourceActionError.SAVE_FAILED) }
            false
        }
    }

    private fun syncRepositories(repositories: List<String>) {
        _state.update { current ->
            if (current.repositories == repositories) return@update current
            val retainedKeys = repositories.mapNotNull(DriverSources::identity).toSet()
            current.copy(
                repositories = repositories,
                expandedRepository = current.expandedRepository?.takeIf { expanded ->
                    DriverSources.identity(expanded) in retainedKeys
                },
                repositoryReleases = current.repositoryReleases.filterKeys { it in retainedKeys },
            )
        }
    }

    fun clearDriverSourceActionError() {
        _state.update { it.copy(sourceActionError = null) }
    }

    fun toggleDriverRepository(repository: String): Job = scope.launch {
        val normalized = DriverSources.normalize(repository) ?: return@launch
        val key = DriverSources.identity(normalized) ?: return@launch
        val current = _state.value
        if (current.expandedRepository?.let(DriverSources::identity) == key) {
            _state.update { it.copy(expandedRepository = null) }
            return@launch
        }
        _state.update { it.copy(expandedRepository = normalized) }
        if (current.repositoryReleases[key]?.hasLoaded == true ||
            current.repositoryReleases[key]?.isLoading == true
        ) {
            return@launch
        }
        loadDriverRepositoryReleases(normalized, key)
    }

    private suspend fun loadDriverRepositoryReleases(repository: String, key: String) {
        _state.update {
            it.copy(
                repositoryReleases = it.repositoryReleases +
                    (key to DriverRepositoryReleases(isLoading = true)),
            )
        }
        try {
            awaitNextFrame()
            val releases = fetchReleases(repository)
            _state.update { state ->
                if (state.repositories.none { DriverSources.identity(it) == key }) return@update state
                state.copy(
                    repositoryReleases = state.repositoryReleases +
                        (key to DriverRepositoryReleases(releases = releases, hasLoaded = true)),
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _state.update { state ->
                if (state.repositories.none { DriverSources.identity(it) == key }) return@update state
                state.copy(
                    repositoryReleases = state.repositoryReleases +
                        (key to DriverRepositoryReleases(hasError = true)),
                )
            }
        }
    }

    fun retryDriverRepository(repository: String): Job = scope.launch {
        val normalized = DriverSources.normalize(repository) ?: return@launch
        val key = DriverSources.identity(normalized) ?: return@launch
        _state.update {
            it.copy(
                expandedRepository = normalized,
                repositoryReleases = it.repositoryReleases - key,
            )
        }
        loadDriverRepositoryReleases(normalized, key)
    }

    fun downloadDriverAsset(asset: DriverReleaseAsset) {
        if (_state.value.isBusy || driverDownloadJob?.isActive == true) return
        _state.update {
            it.copy(
                isBusy = true,
                importError = null,
                importedDriver = null,
                download = DriverDownloadUiState(asset = asset),
            )
        }
        driverDownloadJob = scope.launch {
            try {
                when (
                    val result = downloadAndImport(
                        asset,
                        ::updateDriverDownloadProgress,
                    ) {
                        _state.update { state ->
                            state.copy(
                                download = state.download?.copy(isImporting = true),
                            )
                        }
                    }
                ) {
                    is DriverImportResult.Accepted -> {
                        _state.update { state ->
                            state.copy(
                                download = null,
                                importedDriver = result.driver,
                                drivers = state.drivers.filterNot {
                                    it.driverId == result.driver.driverId
                                } + result.driver,
                                listStatus = DriverListStatus.STALE,
                            )
                        }
                        refreshDriverList()
                    }
                    is DriverImportResult.Rejected -> _state.update { state ->
                        state.copy(
                            download = state.download?.copy(
                                error = result.error,
                                isImporting = false,
                            ),
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { state ->
                    state.copy(
                        download = state.download?.copy(
                            error = DriverArchiveError.TRANSFER_FAILED,
                            isImporting = false,
                        ),
                    )
                }
            } finally {
                _state.update { it.copy(isBusy = false) }
                driverDownloadJob = null
            }
        }
    }

    private fun updateDriverDownloadProgress(progress: DriverDownloadProgress) {
        _state.update { state ->
            state.copy(
                download = state.download?.copy(
                    downloadedBytes = progress.downloadedBytes,
                    totalBytes = progress.totalBytes,
                ),
            )
        }
    }

    fun cancelDriverDownload() {
        if (_state.value.download?.isImporting == true) return
        driverDownloadJob?.cancel()
        _state.update { it.copy(download = null) }
    }

    fun dismissDriverDownload() {
        _state.update { it.copy(download = null) }
    }

    fun refreshDrivers(): Job = scope.launch {
        val current = _state.value
        if (current.isBusy || !current.canRetryList) return@launch
        _state.update { it.copy(isBusy = true) }
        try {
            refreshDriverList()
        } finally {
            _state.update { it.copy(isBusy = false) }
        }
    }

    private suspend fun refreshDriverList() {
        try {
            val installed = listInstalled()
            _state.update { it.withVerifiedList(installed) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _state.update { it.afterListFailure() }
        }
    }

    private fun launchNow(block: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { block() }
    }
}
