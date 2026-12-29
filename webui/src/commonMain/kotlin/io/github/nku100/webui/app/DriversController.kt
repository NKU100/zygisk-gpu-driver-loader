package io.github.nku100.webui.app

import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverDeleteOutcome
import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverImportPhase
import io.github.nku100.webui.data.DriverImportProgress
import io.github.nku100.webui.data.DriverImportResult
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverRelease
import io.github.nku100.webui.data.DriverReleaseAsset
import io.github.nku100.webui.data.DriverRepository
import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.platform.PickedDriverZip
import io.github.nku100.webui.platform.awaitNextFrame
import io.github.nku100.webui.ui.screen.drivers.DriverAppsDraft
import io.github.nku100.webui.ui.screen.drivers.DriverImportUiState
import io.github.nku100.webui.ui.screen.drivers.DriverRepositoryReleases
import io.github.nku100.webui.ui.screen.drivers.DriverSortConfig
import io.github.nku100.webui.ui.screen.drivers.DriverSourceActionError
import io.github.nku100.webui.ui.screen.drivers.DriversUiState
import io.github.nku100.webui.ui.screen.drivers.withPackageDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

class DriversController internal constructor(
    private val moduleController: ModuleController,
    private val scope: CoroutineScope,
    private val listInstalled: suspend () -> List<DriverInfo> = DriverRepository::listDrivers,
    private val importZip: suspend (
        String, String, (DriverImportProgress) -> Unit,
    ) -> DriverImportResult = DriverRepository::importDriverZip,
    private val deleteInstalled: suspend (String, Boolean) -> DriverDeleteOutcome = DriverRepository::deleteDriver,
    private val downloadAndImport: suspend (
        DriverReleaseAsset,
        (DriverImportProgress) -> Unit,
    ) -> DriverImportResult = DriverRepository::downloadAndImportDriver,
    internal val catalog: ReleaseCatalog = ReleaseCatalog(scope),
    private val fetchReleases: suspend (String) -> List<DriverRelease> = DriverSources::fetchReleases,
) {
    private val _state = MutableStateFlow(DriversUiState())
    val state: StateFlow<DriversUiState> = _state.asStateFlow()

    private var driverDownloadJob: Job? = null
    private var savingRepositories = false
    private var listRequestId = 0L

    fun load() {
        launchNow {
            syncRepositories(DriverSources.effective(moduleController.state.value.config.driverRepositories))
            refreshDriverList()
        }
    }

    fun updateFromConfig(config: ModuleConfig) {
        // ModuleController publishes the optimistic config before the disk write finishes.
        if (savingRepositories) return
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

    internal fun importDriverZip(zip: PickedDriverZip): Job =
        startImport(DriverImportUiState("", DriverImportProgress(DriverImportPhase.READING))) {
            zip.importWith({ name, completed, total ->
                updateProgress(DriverImportProgress(DriverImportPhase.READING, completed, total), name)
            }) { path, name -> importZip(path, name) { updateProgress(it) } }
        }

    fun downloadDriverAsset(asset: DriverReleaseAsset) {
        val initial = DriverImportProgress(DriverImportPhase.DOWNLOADING)
        startImport(DriverImportUiState(asset.name, initial, asset)) {
            val job = currentCoroutineContext().job
            downloadAndImport(asset) { if (job.isActive) updateProgress(it) }
        }
    }

    private fun startImport(
        dialog: DriverImportUiState,
        performImport: suspend () -> DriverImportResult,
    ): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        // Reserve the dialog before copying. Even immediate cancellation must run the finally block.
        while (true) {
            val current = _state.value
            if (current.isBusy || current.importDialog != null) return@launch
            val pending = current.copy(isBusy = true, importDialog = dialog, deleteError = null)
            if (_state.compareAndSet(current, pending)) break
        }
        if (dialog.asset != null) driverDownloadJob = coroutineContext.job
        try {
            val result = try {
                performImport()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                DriverImportResult.Rejected(
                    if (dialog.asset == null) DriverArchiveError.STORAGE_ERROR else DriverArchiveError.TRANSFER_FAILED,
                )
            }
            coroutineContext.ensureActive()
            when (result) {
                is DriverImportResult.Accepted -> {
                    _state.update { it.afterSuccessfulImport(result.driver) }
                    refreshDriverList()
                }
                is DriverImportResult.Rejected -> if (result.error != DriverArchiveError.CANCELLED) {
                    _state.update { it.afterImportFailure(result.error) }
                }
            }
        } finally {
            // A cancelled transfer may still be cleaning up after its replacement has started.
            if (dialog.asset == null || driverDownloadJob === coroutineContext.job) {
                driverDownloadJob = null
                _state.update { it.copy(isBusy = false, importDialog = it.importDialog?.takeIf { dialog -> dialog.isFinished }) }
            }
        }
    }

    private fun updateProgress(progress: DriverImportProgress, fileName: String? = null) {
        _state.update { state ->
            val dialog = state.importDialog ?: return@update state
            state.copy(importDialog = dialog.copy(fileName = fileName ?: dialog.fileName, progress = progress))
        }
    }

    fun cancelDriverDownload() {
        val dialog = _state.value.importDialog ?: return
        if (!dialog.canCancel) return
        val job = driverDownloadJob ?: return
        driverDownloadJob = null
        job.cancel()
        _state.update { it.copy(isBusy = false, importDialog = null) }
    }

    fun dismissDriverImport() {
        _state.update { if (it.importDialog?.isFinished == true) it.copy(importDialog = null) else it }
    }

    fun deleteDriver(driverId: String, resetBindings: Boolean = false): Job = scope.launch {
        val current = _state.value
        if (current.isBusy || current.importDialog != null || (!resetBindings && current.isBound(driverId, moduleController.state.value.config))) {
            return@launch
        }
        _state.update {
            it.copy(
                isBusy = true,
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

    suspend fun addDefaultDriverRepositories(selected: List<String>): Boolean =
        saveDriverRepositories(DriverSources.addDefaults(_state.value.repositories, selected))

    suspend fun removeDriverRepositories(selected: List<String>): Boolean =
        saveDriverRepositories(DriverSources.remove(_state.value.repositories, selected))

    private suspend fun saveDriverRepositories(repositories: List<String>): Boolean {
        if (savingRepositories) return false
        savingRepositories = true
        val before = _state.value.repositories
        return try {
            val saved = moduleController.updateConfigAndWait(reportFailure = false) { current ->
                check(DriverSources.effective(current.driverRepositories) == before)
                current.copy(driverRepositories = repositories)
            }
            if (!saved) {
                _state.update { it.copy(sourceActionError = DriverSourceActionError.SAVE_FAILED) }
                return false
            }
            syncRepositories(repositories)
            _state.update { it.copy(sourceActionError = null) }
            val retained = repositories.mapNotNull(DriverSources::identity).toSet()
            for (name in before) {
                if (DriverSources.identity(name) !in retained) catalog.remove(name)
            }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _state.update { it.copy(sourceActionError = DriverSourceActionError.SAVE_FAILED) }
            false
        } finally {
            savingRepositories = false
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
        // The initial load can still be in flight when an import or deletion starts a newer read.
        val requestId = ++listRequestId
        try {
            val installed = listInstalled()
            if (requestId == listRequestId) _state.update { it.withVerifiedList(installed) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (requestId == listRequestId) _state.update { it.afterListFailure() }
        }
    }

    private fun launchNow(block: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { block() }
    }
}
