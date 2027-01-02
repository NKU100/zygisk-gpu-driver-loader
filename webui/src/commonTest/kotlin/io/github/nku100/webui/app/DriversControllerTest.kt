package io.github.nku100.webui.app

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.data.ConfigRepository
import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverDeleteOutcome
import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverImportPhase
import io.github.nku100.webui.data.DriverImportProgress
import io.github.nku100.webui.data.DriverImportResult
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.data.DriverReleaseAsset
import io.github.nku100.webui.data.TestConfigFileStore
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.data.ModuleRepository
import io.github.nku100.webui.data.PackageSettings
import io.github.nku100.webui.platform.RootEnvironment
import io.github.nku100.webui.platform.PackageInfo
import io.github.nku100.webui.ui.screen.drivers.DriverAppsDraft
import io.github.nku100.webui.ui.screen.drivers.DriverAppsSaveResult
import io.github.nku100.webui.ui.screen.drivers.DriverListStatus
import io.github.nku100.webui.ui.screen.drivers.DriverNotice
import io.github.nku100.webui.ui.screen.drivers.DriverSortConfig
import io.github.nku100.webui.ui.screen.drivers.DriverSortType
import io.github.nku100.webui.ui.screen.drivers.DriverSourceActionError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriversControllerTest {
    private class FakeFileStore(
        val files: MutableMap<String, String> = mutableMapOf(),
        var failWrites: Boolean = false,
        val writeGate: CompletableDeferred<Unit>? = null,
    ) : TestConfigFileStore() {
        var writes = 0
        var guardedDrivers = emptySet<String>()

        override suspend fun replaceIfUnchanged(
            path: String,
            expected: String?,
            content: String,
            requiredDrivers: Set<String>,
        ): Boolean {
            guardedDrivers = requiredDrivers
            return super.replaceIfUnchanged(path, expected, content, requiredDrivers)
        }

        override suspend fun exists(path: String): Boolean = path in files

        override suspend fun read(path: String): String =
            files[path] ?: error("Missing file: $path")

        override suspend fun write(path: String, content: String) {
            writeGate?.await()
            writes++
            if (failWrites) error("write failed")
            files[path] = content
        }
    }

    private val moduleProp = """
        name=GPU Driver Loader
        version=v1.0.0
        author=NKU100
    """.trimIndent()

    private val installed = DriverInfo(
        driverId = "driver-a",
        name = "Driver A",
        libraryName = "liba.so",
        abi = "arm64-v8a",
        importedAtEpochMillis = 1L,
        archiveSha256 = "a".repeat(64),
    )

    @Test
    fun descriptionUsesVerifiedDriverCountsAcrossImportsFailuresAndDeletion() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val counts = mutableListOf<Pair<Int?, Int?>>()
        val module = ModuleController(
            ConfigRepository(files), ModuleRepository(files), { RootEnvironment(available = true) }, {}, this,
            updateDescription = { config, drivers -> counts += config?.targetPackages?.size to drivers },
        )
        var records: List<DriverInfo>? = emptyList()
        val drivers = DriversController(
            moduleController = module,
            scope = this,
            listInstalled = { checkNotNull(records) },
            deleteInstalled = { _, _ ->
                records = emptyList()
                DriverDeleteOutcome(DriverDeleteResult.DELETED)
            },
        )
        module.load()
        assertTrue(counts.isEmpty(), "Loading the index must not overwrite a valid count")
        drivers.load()
        module.toggleTargetPackage("app", true)
        drivers.importDriverZip { _, _ ->
            records = listOf(installed)
            DriverImportResult.Accepted(installed)
        }.join()
        drivers.dismissDriverImport()
        drivers.refreshDrivers().join()
        records = null
        drivers.refreshDrivers().join()
        records = listOf(installed)
        drivers.refreshDrivers().join()
        drivers.deleteDriver(installed.driverId).join()
        assertEquals(
            listOf<Pair<Int?, Int?>>(0 to 0, 1 to 0, 1 to 1, 1 to null, 1 to 1, 1 to 0),
            counts,
        )
    }

    @Test
    fun initialDriverReadFailureDoesNotImplyAnEmptyRegistry() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val counts = mutableListOf<Int?>()
        val module = ModuleController(
            ConfigRepository(files), ModuleRepository(files), { RootEnvironment(available = true) }, {}, this,
            updateDescription = { _, drivers -> counts += drivers },
        )
        val drivers = DriversController(module, this, listInstalled = { error("unreadable index") })
        drivers.load()
        module.load()
        assertEquals(listOf<Int?>(null), counts)
    }

    @Test
    fun selectedZipReservesImportBeforeCopyAndPublishesOnlyOnce() = runTest {
        val files = FakeFileStore()
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            listInstalled = { listOf(installed) },
            importZip = { path, name, progress ->
                assertEquals("/cache/temp.zip", path)
                assertEquals("驱动 O'Brien.zip", name)
                progress(DriverImportProgress(DriverImportPhase.EXTRACTING, 5, 10))
                DriverImportResult.Accepted(installed)
            },
        )
        val copying = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = controller.importDriverZip { report, importZip ->
            report("驱动 O'Brien.zip", 13, null)
            copying.complete(Unit)
            release.await()
            importZip("/cache/temp.zip", "驱动 O'Brien.zip")
        }
        assertTrue(controller.state.value.isBusy)
        copying.await()
        val reading = controller.state.value.importDialog!!
        assertEquals(DriverImportProgress(DriverImportPhase.READING, 13, null), reading.progress)
        assertEquals("驱动 O'Brien.zip", reading.fileName)
        assertFalse(reading.canCancel)
        controller.dismissDriverImport()
        assertEquals(reading, controller.state.value.importDialog)
        assertTrue(controller.state.value.isBusy)
        var secondCopyStarted = false
        controller.importDriverZip { _, _ ->
            secondCopyStarted = true
            DriverImportResult.Accepted(installed)
        }.join()
        assertFalse(secondCopyStarted)
        assertTrue(controller.state.value.isBusy)
        release.complete(Unit)
        first.join()
        assertFalse(controller.state.value.isBusy)
        assertEquals(installed, controller.state.value.importDialog?.driver)
        assertEquals(listOf(installed), controller.state.value.drivers)
        controller.importDriverZip { _, _ -> error("Cannot replace a pending result") }.join()
        assertEquals(installed, controller.state.value.importDialog?.driver)
        controller.dismissDriverImport()
        assertNull(controller.state.value.importDialog)
    }

    @Test
    fun failedAndCancelledCopiesLeaveInstalledDriversAndReleaseBusyState() = runTest {
        val files = FakeFileStore()
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            listInstalled = { listOf(installed) },
        )
        controller.load()
        yield()
        controller.importDriverZip { _, _ -> error("provider denied access") }.join()
        assertEquals(DriverArchiveError.STORAGE_ERROR, controller.state.value.importDialog?.error)
        assertFalse(controller.state.value.isBusy)
        controller.dismissDriverImport()
        val copying = CompletableDeferred<Unit>()
        val job = controller.importDriverZip { _, _ ->
            copying.complete(Unit)
            awaitCancellation()
        }
        copying.await()
        job.cancel()
        job.join()
        assertFalse(controller.state.value.isBusy)
        assertNull(controller.state.value.importDialog)
        assertEquals(listOf(installed), controller.state.value.drivers)
    }

    @Test
    fun loadPublishesInstalledDriversAndConfiguredRepositories() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        configRepository.update { ModuleConfig(driverRepositories = listOf("example/drivers")) }
        val moduleController = createModuleController(files, configRepository, CoroutineScope(coroutineContext))
        moduleController.load()
        yield()
        val controller = DriversController(
            moduleController = moduleController,
            scope = CoroutineScope(coroutineContext),
            listInstalled = { listOf(installed) },
        )

        controller.load()
        yield()

        assertEquals(DriverListStatus.FRESH, controller.state.value.listStatus)
        assertEquals(listOf(installed), controller.state.value.drivers)
        assertEquals(listOf("example/drivers"), controller.state.value.repositories)
    }

    @Test
    fun cancelledTransferCannotPublishLateProgressOrDismissItsRetry() = runTest {
        val files = FakeFileStore()
        val cleanup = CompletableDeferred<Unit>()
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            downloadAndImport = { asset, progress ->
                try {
                    awaitCancellation()
                } finally {
                    if (asset.name == "old.zip") withContext(NonCancellable) {
                        cleanup.await()
                        progress(DriverImportProgress(DriverImportPhase.EXTRACTING))
                    }
                }
            },
        )
        val asset = DriverReleaseAsset("test/repo", "old.zip", "https://example.org/x.zip", 9, 1)
        controller.downloadDriverAsset(asset)
        controller.cancelDriverDownload()
        try {
            assertNull(controller.state.value.importDialog)
            assertFalse(controller.state.value.isBusy)
            controller.downloadDriverAsset(asset.copy(name = "retry.zip"))
        } finally {
            cleanup.complete(Unit)
        }
        yield()
        val retry = controller.state.value
        controller.cancelDriverDownload()
        assertTrue(retry.isBusy)
        assertEquals("retry.zip", retry.importDialog?.fileName)
        assertEquals(DriverImportPhase.DOWNLOADING, retry.importDialog?.progress?.phase)
        assertNull(retry.importDialog?.progress?.totalBytes)
        assertTrue(retry.importDialog?.canCancel == true)
    }

    @Test
    fun immediateCancellationReleasesDownload() = runTest {
        val files = FakeFileStore()
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            downloadAndImport = { _, _ -> awaitCancellation() },
        )
        val asset = DriverReleaseAsset("example/drivers", "driver.zip", "https://example.org/driver.zip", 1024L, 1)
        controller.downloadDriverAsset(asset)
        assertTrue(controller.state.value.importDialog!!.canCancel)
        controller.cancelDriverDownload()
        yield()
        assertNull(controller.state.value.importDialog)
        assertFalse(controller.state.value.isBusy)
    }

    @Test
    fun downloadCanOnlyBeCancelledBeforeExtractionAndFailureStaysUntilDismissed() = runTest {
        val files = FakeFileStore()
        val finish = CompletableDeferred<Unit>()
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            downloadAndImport = { _, progress ->
                progress(DriverImportProgress(DriverImportPhase.EXTRACTING, 37, 70))
                finish.await()
                DriverImportResult.Rejected(DriverArchiveError.INVALID_ZIP)
            },
        )
        controller.downloadDriverAsset(DriverReleaseAsset("test/repo", "driver.zip", "https://example.org/x.zip", 9, 1))
        assertFalse(controller.state.value.importDialog!!.canCancel)
        controller.cancelDriverDownload()
        controller.dismissDriverImport()
        finish.complete(Unit)
        yield()
        val dialog = controller.state.value.importDialog!!
        assertEquals(DriverArchiveError.INVALID_ZIP, dialog.error)
        assertEquals(37, dialog.progress.completedBytes)
        assertFalse(controller.state.value.isBusy)
        controller.dismissDriverImport()
        assertNull(controller.state.value.importDialog)
    }

    @Test
    fun lateInitialListCannotReplaceTheRefreshAfterImport() = runTest {
        for (failLate in listOf(false, true)) {
            val files = FakeFileStore()
            val initial = CompletableDeferred<List<DriverInfo>>()
            var calls = 0
            val controller = DriversController(
                moduleController = createModuleController(files, ConfigRepository(files), this),
                scope = this,
                listInstalled = { if (++calls == 1) initial.await() else listOf(installed) },
            )
            controller.load()
            controller.importDriverZip { _, _ -> DriverImportResult.Accepted(installed) }.join()
            assertEquals(2, calls)
            assertEquals(listOf(installed), controller.state.value.drivers)

            if (failLate) initial.completeExceptionally(IllegalStateException("old read failed"))
            else initial.complete(emptyList())
            yield()

            val state = controller.state.value
            assertEquals(listOf(installed), state.drivers)
            assertEquals(DriverListStatus.FRESH, state.listStatus)
            assertEquals(installed, state.importDialog?.driver)
        }
    }

    @Test
    fun downloadOffersRetryOnlyAfterTheFollowUpReadFails() = runTest {
        val files = FakeFileStore()
        var read = CompletableDeferred<List<DriverInfo>>()
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            listInstalled = { read.await() },
            downloadAndImport = { _, progress ->
                progress(DriverImportProgress(DriverImportPhase.EXTRACTING))
                DriverImportResult.Accepted(installed)
            },
        )
        val asset = DriverReleaseAsset("example/drivers", "driver.zip", "https://example.org/driver.zip", 1024L, 1)

        controller.downloadDriverAsset(asset)
        yield()
        val pending = controller.state.value
        assertTrue(pending.isBusy)
        assertFalse(pending.importDialog!!.canCancel)
        controller.cancelDriverDownload()
        assertEquals(installed, pending.importDialog.driver)
        assertEquals(listOf(installed), pending.drivers)
        assertFalse(pending.canRetryList)

        read.completeExceptionally(IllegalStateException("list read failed"))
        yield()
        val failed = controller.state.value
        assertFalse(failed.isBusy)
        assertTrue(failed.canRetryList)
        assertEquals(DriverListStatus.STALE, failed.listStatus)
        assertEquals(listOf(installed), failed.drivers)

        read = CompletableDeferred(listOf(installed))
        controller.refreshDrivers().join()
        assertFalse(controller.state.value.canRetryList)
        assertEquals(DriverListStatus.FRESH, controller.state.value.listStatus)
    }

    @Test
    fun sortConfigRemainsInSessionAcrossListRefresh() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        val moduleController = createModuleController(files, configRepository, CoroutineScope(coroutineContext))
        moduleController.load()
        yield()
        val controller = DriversController(
            moduleController = moduleController,
            scope = CoroutineScope(coroutineContext),
            listInstalled = { listOf(installed) },
        )

        controller.load()
        yield()
        val expected = DriverSortConfig(DriverSortType.NAME, reversed = true)
        controller.updateSortConfig(expected)
        controller.load()
        yield()

        assertEquals(expected, controller.state.value.sortConfig)
        assertEquals(listOf(installed), controller.state.value.drivers)
    }

    @Test
    fun immediateDriverSelectionPreservesLegacyFieldsWrittenByAnOlderClient() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val disk = ConfigRepository(files)
        val moduleController = createModuleController(files, disk, this)
        moduleController.load()
        yield()
        val controller = DriversController(moduleController, this, listInstalled = { listOf(installed) })
        controller.load()
        yield()
        files.files[ModuleInfo.CONFIG_PATH] =
            """{"packageSettings":{"com.example.app":{"driverId":"another","note":"other client"}}}"""
        controller.setPackageDriver("com.example.app", installed.driverId)
        yield()
        val expected = PackageSettings(driverId = installed.driverId)
        assertEquals(expected, disk.load().packageSettings["com.example.app"])
        assertEquals(expected, moduleController.packageSettings("com.example.app"))
        assertTrue(files.read(ModuleInfo.CONFIG_PATH).contains("other client"))
    }

    @Test
    fun queuedDriverChangesKeepTheLastSelection() = runTest {
        checkQueuedSelection("driver-b")
    }

    @Test
    fun queuedDriverChangesCanReturnToTheSystemDriver() = runTest {
        checkQueuedSelection("")
    }

    private suspend fun checkQueuedSelection(last: String) {
        val gate = CompletableDeferred<Unit>()
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp), writeGate = gate)
        val disk = ConfigRepository(files)
        val name = "com.example.app"
        val module = coroutineScope {
            val client = createModuleController(files, disk, this)
            client.load()
            val drivers = DriversController(client, this, listInstalled = {
                listOf(installed, installed.copy(driverId = "driver-b"))
            })
            drivers.load()
            client.setNavigationBadgeEnabled(false)
            drivers.setPackageDriver(name, installed.driverId)
            drivers.setPackageDriver(name, last)
            gate.complete(Unit)
            client
        }
        val saved = disk.load()
        assertFalse(saved.enableNavigationBadge)
        assertEquals(last, saved.packageSettings[name]?.driverId.orEmpty())
        assertEquals(saved, module.state.value.config)
    }

    @Test
    fun rejectedBindingRefreshesTheInstalledDriverList() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val module = createModuleController(files, ConfigRepository(files), this)
        module.load()
        yield()
        var drivers = listOf(installed)
        val controller = DriversController(module, this, listInstalled = { drivers })
        controller.load()
        yield()
        assertEquals(drivers, controller.state.value.drivers)
        drivers = emptyList()
        files.failWrites = true
        controller.setPackageDriver("com.example.app", installed.driverId)
        yield()
        assertTrue(controller.state.value.drivers.isEmpty())
        assertEquals("", module.packageSettings("com.example.app").driverId)
    }

    @Test
    fun driverBindingIsValidatedAndSurvivesTogglingTheHook() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        val moduleController = createModuleController(files, configRepository, CoroutineScope(coroutineContext))
        moduleController.load()
        yield()
        val controller = DriversController(
            moduleController = moduleController,
            scope = CoroutineScope(coroutineContext),
            listInstalled = { listOf(installed) },
        )
        controller.load()
        yield()

        controller.setPackageDriver("com.example.app", "missing")
        yield()
        assertTrue(moduleController.state.value.config.packageSettings.isEmpty())

        controller.setPackageDriver("com.example.app", installed.driverId)
        yield()
        assertEquals(
            installed.driverId,
            moduleController.state.value.config.packageSettings.getValue("com.example.app").driverId,
        )

        moduleController.toggleTargetPackage("com.example.app", true)
        yield()

        val saved = configRepository.load()
        assertEquals(installed.driverId, saved.packageSettings.getValue("com.example.app").driverId)
        assertEquals(listOf("com.example.app"), saved.targetPackages)
    }

    @Test
    fun batchSaveRequiresSuccessfulConfigLoadAndPreservesRestoredSettingsAfterRetry() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.CONFIG_PATH to "{"))
        val repository = ConfigRepository(files)
        val module = createModuleController(files, repository, this)
        val drivers = DriversController(module, this, listInstalled = { listOf(installed) })
        drivers.load()
        yield()
        val packages = listOf(PackageInfo("com.example.new", "New"))
        val unsafeDraft = DriverAppsDraft.create(installed.driverId, packages, ModuleConfig())
            .toggle("com.example.new")
        module.load()
        yield()
        val original = ModuleConfig(
            themeMode = "DARK",
            targetPackages = listOf("com.example.keep"),
            packageSettings = mapOf("com.example.keep" to PackageSettings(driverId = "keep")),
        )
        files.files[ModuleInfo.CONFIG_PATH] = ConfigRepository.encode(original)

        assertEquals(DriverAppsSaveResult.Failed, drivers.saveDriverApps(unsafeDraft))
        module.setEnableBlur(!original.enableBlur)
        yield()
        assertEquals(original, repository.load())

        module.load()
        yield()
        // Missing module.prop must not block a successful config retry.
        val draft = DriverAppsDraft.create(installed.driverId, packages, module.state.value.config)
            .toggle("com.example.new")
        assertEquals(DriverAppsSaveResult.Saved, drivers.saveDriverApps(draft))
        assertEquals(
            original.copy(
                targetPackages = original.targetPackages + "com.example.new",
                packageSettings = original.packageSettings +
                    ("com.example.new" to PackageSettings(driverId = installed.driverId)),
            ),
            repository.load(),
        )
    }

    @Test
    fun batchSaveDoesNotCreateAConfigUntilAbsenceIsConfirmed() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val repository = ConfigRepository(files)
        val module = createModuleController(files, repository, this)
        val drivers = DriversController(module, this, listInstalled = { listOf(installed) })
        drivers.load()
        yield()
        val draft = DriverAppsDraft.create(
            installed.driverId, listOf(PackageInfo("com.example.new", "New")), ModuleConfig(),
        ).toggle("com.example.new")

        assertEquals(DriverAppsSaveResult.Failed, drivers.saveDriverApps(draft))
        assertFalse(files.exists(ModuleInfo.CONFIG_PATH))
        module.load()
        yield()
        assertEquals(DriverAppsSaveResult.Saved, drivers.saveDriverApps(draft))
        assertEquals(listOf("com.example.new"), repository.load().targetPackages)
    }

    private val batchApps = listOf(PackageInfo("game.one", "One"), PackageInfo("game.two", "Two"))

    private suspend fun CoroutineScope.withBatch(
        block: suspend (DriversController, ModuleController, ConfigRepository, DriverAppsDraft) -> Unit,
    ) {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val disk = ConfigRepository(files)
        val module = createModuleController(files, disk, this)
        module.load()
        yield()
        val controller = DriversController(module, this, listInstalled = { listOf(installed) })
        controller.load()
        yield()
        val draft = DriverAppsDraft.create(installed.driverId, batchApps, module.state.value.config)
            .toggle("game.one").toggle("game.two")
        block(controller, module, disk, draft)
    }

    @Test
    fun batchPreservesAnotherClientsSwitchAndUnrelatedBindings() = runTest {
        withBatch { controller, _, disk, draft ->
            disk.update {
                it.copy(
                    enabled = false,
                    packageSettings = mapOf("other" to PackageSettings(driverId = "other")),
                )
            }
            assertEquals(DriverAppsSaveResult.Saved, controller.saveDriverApps(draft))
            val saved = disk.load()
            assertFalse(saved.enabled)
            assertEquals(installed.driverId, saved.packageSettings.getValue("game.one").driverId)
            assertEquals("other", saved.packageSettings.getValue("other").driverId)
        }
    }

    @Test
    fun oneChangedDriverRejectsBothRowsAndKeepsDraft() = runTest {
        withBatch { controller, module, disk, draft ->
            val latest = disk.update {
                it.copy(packageSettings = mapOf("game.two" to PackageSettings(driverId = "external")))
            }
            assertEquals(DriverAppsSaveResult.Conflict(latest), controller.saveDriverApps(draft))
            assertEquals(latest, disk.load())
            assertEquals(latest, module.state.value.config)
            assertEquals(2, draft.modifiedCount)
        }
    }

    @Test
    fun concurrentlyEnabledSystemDriverRejectsTheEntireBatch() = runTest {
        withBatch { controller, _, disk, draft ->
            val latest = disk.update { it.copy(targetPackages = listOf("game.two")) }
            assertEquals(DriverAppsSaveResult.Conflict(latest), controller.saveDriverApps(draft))
            assertEquals(latest, disk.load())
        }
    }

    @Test
    fun identicalExternalBindingDoesNotConflictWithTheRemainingRow() = runTest {
        withBatch { controller, _, disk, draft ->
            disk.update {
                it.copy(
                    targetPackages = listOf("game.two"),
                    packageSettings = mapOf("game.two" to PackageSettings(driverId = installed.driverId)),
                )
            }
            assertEquals(DriverAppsSaveResult.Saved, controller.saveDriverApps(draft))
            assertEquals(setOf("game.one", "game.two"), disk.load().targetPackages.toSet())
        }
    }

    @Test
    fun staleBatchCannotRecreateAnUninstalledDriverOrRestoreOldBindings() = runTest {
        val original = ModuleConfig(packageSettings = mapOf("other" to PackageSettings(driverId = installed.driverId)))
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val disk = ConfigRepository(files)
        disk.update { original }
        val module = createModuleController(files, disk, this)
        module.load()
        yield()
        var available = listOf(installed)
        val controller = DriversController(module, this, listInstalled = { available })
        controller.load()
        yield()
        val draft = DriverAppsDraft.create(installed.driverId, batchApps, original).toggle("game.one")
        available = emptyList()
        disk.update { it.copy(packageSettings = emptyMap()) }
        val writes = files.writes
        assertEquals(DriverAppsSaveResult.DriverUnavailable, controller.saveDriverApps(draft))
        assertEquals(writes, files.writes)
        assertEquals(ModuleConfig(), disk.load())
        assertTrue(controller.state.value.drivers.isEmpty())
        assertEquals(disk.load(), module.state.value.config)
        assertEquals(1, draft.modifiedCount)
    }

    @Test
    fun batchRefusesAnUnverifiedDriverListAndCanRetry() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val disk = ConfigRepository(files)
        val module = createModuleController(files, disk, this)
        module.load()
        yield()
        var fail = false
        val controller = DriversController(module, this, listInstalled = {
            if (fail) error("offline")
            listOf(installed)
        })
        controller.load()
        yield()
        val draft = DriverAppsDraft.create(installed.driverId, batchApps, ModuleConfig()).toggle("game.one")
        fail = true
        assertEquals(DriverAppsSaveResult.Failed, controller.saveDriverApps(draft))
        assertEquals(ModuleConfig(), disk.load())
        assertEquals(DriverListStatus.STALE, controller.state.value.listStatus)
        fail = false
        assertEquals(DriverAppsSaveResult.Saved, controller.saveDriverApps(draft))
        assertEquals(installed.driverId, disk.load().packageSettings["game.one"]?.driverId)
    }

    @Test
    fun evenAnUnbindOnlyBatchGuardsItsDriverDuringPublication() = runTest {
        val original = ModuleConfig(packageSettings = mapOf("game.one" to PackageSettings(driverId = installed.driverId)))
        val files = FakeFileStore(mutableMapOf(
            ModuleInfo.MODULE_PROP_PATH to moduleProp,
            ModuleInfo.CONFIG_PATH to ConfigRepository.encode(original),
        ))
        val disk = ConfigRepository(files)
        val module = createModuleController(files, disk, this)
        module.load()
        yield()
        val controller = DriversController(module, this, listInstalled = { listOf(installed) })
        controller.load()
        yield()
        val draft = DriverAppsDraft.create(installed.driverId, batchApps, original).toggle("game.one")

        assertEquals(DriverAppsSaveResult.Saved, controller.saveDriverApps(draft))
        assertEquals(setOf(installed.driverId), files.guardedDrivers)
        assertEquals(ModuleConfig(), disk.load())
    }

    @Test
    fun savingDriverAppsAppliesOneAtomicConfigUpdate() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        val original = ModuleConfig(
            targetPackages = listOf("com.example.on"),
            packageSettings = mapOf(
                "com.example.on" to PackageSettings(driverId = installed.driverId),
                "com.example.other" to PackageSettings(driverId = "other-driver"),
            ),
        )
        configRepository.update { original }
        val moduleController = createModuleController(files, configRepository, CoroutineScope(coroutineContext))
        moduleController.load()
        yield()
        val controller = DriversController(
            moduleController = moduleController,
            scope = CoroutineScope(coroutineContext),
            listInstalled = { listOf(installed) },
        )
        controller.load()
        yield()
        val packages = listOf(
            PackageInfo("com.example.on", "On App"),
            PackageInfo("com.example.off", "Off App"),
            PackageInfo("com.example.other", "Other App"),
        )
        val draft = DriverAppsDraft.create(installed.driverId, packages, original)
            .toggle("com.example.on")
            .toggle("com.example.off")

        assertEquals(DriverAppsSaveResult.Saved, controller.saveDriverApps(draft))

        val saved = configRepository.load()
        assertEquals(setOf("com.example.off"), saved.targetPackages.toSet())
        assertNull(saved.packageSettings["com.example.on"])
        assertEquals(installed.driverId, saved.packageSettings.getValue("com.example.off").driverId)
        assertEquals("other-driver", saved.packageSettings.getValue("com.example.other").driverId)
    }

    @Test
    fun savingDriverAppsFailureRestoresConfigAndLeavesDraftUnmodified() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        val original = ModuleConfig(
            targetPackages = listOf("com.example.on"),
            packageSettings = mapOf(
                "com.example.on" to PackageSettings(driverId = installed.driverId),
            ),
        )
        configRepository.update { original }
        val toasts = mutableListOf<String>()
        val moduleController = ModuleController(
            configRepository = configRepository,
            moduleRepository = ModuleRepository(files),
            rootEnvironment = { RootEnvironment() },
            toast = { toasts += it },
            scope = CoroutineScope(coroutineContext),
        )
        moduleController.load()
        yield()
        val controller = DriversController(
            moduleController = moduleController,
            scope = CoroutineScope(coroutineContext),
            listInstalled = { listOf(installed) },
        )
        controller.load()
        yield()
        val draft = DriverAppsDraft.create(
            installed.driverId,
            listOf(
                PackageInfo("com.example.on", "On App"),
                PackageInfo("com.example.off", "Off App"),
            ),
            original,
        ).toggle("com.example.off")
        files.failWrites = true

        assertEquals(DriverAppsSaveResult.Failed, controller.saveDriverApps(draft))

        assertEquals(original, moduleController.state.value.config)
        assertEquals(original, configRepository.load())
        assertTrue(draft.hasChanges)
        assertTrue(toasts.isEmpty(), "The editor reports a single localized error for batch saves")
        files.failWrites = false
        assertEquals(DriverAppsSaveResult.Saved, controller.saveDriverApps(draft))
        assertEquals(listOf("com.example.on", "com.example.off"), configRepository.load().targetPackages)
    }

    @Test
    fun repositoryEditsValidateAndOnlyPublishSuccessfulSaves() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        val moduleController = createModuleController(files, configRepository, CoroutineScope(coroutineContext))
        moduleController.load()
        yield()
        val controller = DriversController(
            moduleController = moduleController,
            scope = CoroutineScope(coroutineContext),
            listInstalled = { emptyList() },
        )
        controller.load()
        yield()

        assertFalse(controller.addDriverRepository("http://example.com/drivers"))
        assertEquals(DriverSourceActionError.INVALID_REPOSITORY, controller.state.value.sourceActionError)

        assertTrue(controller.addDriverRepository("https://github.com/Example/Drivers/releases"))
        assertTrue("Example/Drivers" in controller.state.value.repositories)
        assertTrue("Example/Drivers" in moduleController.state.value.config.driverRepositories.orEmpty())

        assertFalse(controller.addDriverRepository("example/drivers"))
        assertEquals(DriverSourceActionError.REPOSITORY_EXISTS, controller.state.value.sourceActionError)

        val savedRepositories = controller.state.value.repositories
        files.failWrites = true
        assertFalse(controller.removeDriverRepositories(listOf("Example/Drivers")))
        assertEquals(DriverSourceActionError.SAVE_FAILED, controller.state.value.sourceActionError)
        assertEquals(savedRepositories, controller.state.value.repositories)
        assertTrue("Example/Drivers" in moduleController.state.value.config.driverRepositories.orEmpty())
    }

    @Test
    fun repositoryBatchesWriteOnceAndRetainExplicitEmptyListsAndDriverBindings() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val config = ConfigRepository(files)
        val saved = ModuleConfig(
            packageSettings = mapOf("app.game" to PackageSettings(driverId = installed.driverId)),
            targetPackages = listOf("app.game"),
        )
        config.update { saved }
        val module = createModuleController(files, config, this)
        module.load()
        yield()
        val cache = ReleaseCatalogTest.Store()
        val controller = DriversController(
            module, this, listInstalled = { listOf(installed) },
            catalog = ReleaseCatalog(this, cache),
        )
        controller.load()
        yield()
        val before = files.writes
        val defaults = DriverSources.defaults
        files.failWrites = true
        assertFalse(controller.removeDriverRepositories(defaults))
        assertTrue(cache.removed.isEmpty())
        assertEquals(defaults, controller.state.value.repositories)
        files.failWrites = false
        assertTrue(controller.removeDriverRepositories(defaults.map { it.lowercase() }))
        assertEquals(before + 2, files.writes)
        assertEquals(defaults, cache.removed)
        assertEquals(saved.copy(driverRepositories = emptyList()), config.load())
        assertTrue(DriverSources.effective(config.load().driverRepositories).isEmpty())
        assertTrue(controller.addDefaultDriverRepositories(listOf(defaults[3], "foreign/repo", defaults[1].lowercase())))
        assertEquals(before + 3, files.writes)
        assertEquals(saved.copy(driverRepositories = listOf(defaults[1], defaults[3])), config.load())
        assertEquals(listOf(installed), controller.state.value.drivers)
    }

    @Test
    fun pullRefreshesHealthyListWithoutStartingConcurrentReads() = runTest {
        val files = FakeFileStore()
        val update = CompletableDeferred<List<DriverInfo>>()
        var reads = 0
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            listInstalled = { if (++reads == 1) listOf(installed) else update.await() },
        )
        controller.load()
        yield()
        val refresh = controller.refreshDrivers()
        yield()
        val duplicate = controller.refreshDrivers()
        yield()
        assertTrue(controller.state.value.isRefreshing)
        assertEquals(listOf(installed), controller.state.value.drivers)
        update.complete(emptyList())
        refresh.join()
        duplicate.join()
        assertEquals(2, reads)
        assertTrue(controller.state.value.showEmptyState)
        assertFalse(controller.state.value.isRefreshing)
        controller.refreshDrivers().join()
        assertEquals(3, reads)
        assertFalse(controller.state.value.isBusy)
    }

    @Test
    fun refreshFailuresKeepCardsAndOnlyTheLatestRetryNotice() = runTest {
        val files = FakeFileStore()
        var fail = false
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            listInstalled = { if (fail) error("read failed") else listOf(installed) },
        )
        controller.load()
        yield()
        fail = true
        controller.refreshDrivers().join()
        val first = assertIs<DriverNotice.RefreshFailed>(controller.state.value.notice)
        controller.refreshDrivers().join()
        val second = assertIs<DriverNotice.RefreshFailed>(controller.state.value.notice)
        controller.dismissNotice(first)
        assertEquals(second, controller.state.value.notice)
        assertEquals(listOf(installed), controller.state.value.drivers)
        assertFalse(controller.state.value.isRefreshing)

        fail = false
        controller.refreshDrivers().join()
        assertNull(controller.state.value.notice)
        assertEquals(DriverListStatus.FRESH, controller.state.value.listStatus)
    }

    @Test
    fun initialReadFailureHasOnlyInlineRetryAndCancelledPullCanBeRetried() = runTest {
        val files = FakeFileStore()
        var reads = 0
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            listInstalled = {
                when (++reads) {
                    1 -> error("unavailable")
                    2 -> awaitCancellation()
                    else -> listOf(installed)
                }
            },
        )
        controller.load()
        yield()
        assertTrue(controller.state.value.canRetryList)
        assertNull(controller.state.value.notice)
        val pull = controller.refreshDrivers()
        yield()
        pull.cancel()
        pull.join()
        assertFalse(controller.state.value.isRefreshing)
        assertFalse(controller.state.value.isBusy)
        assertNull(controller.state.value.notice)
        controller.refreshDrivers().join()
        assertEquals(listOf(installed), controller.state.value.drivers)
    }

    @Test
    fun failedUninstallDoesNotLeaveAnErrorInTheList() = runTest {
        val files = FakeFileStore()
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            listInstalled = { listOf(installed) },
            deleteInstalled = { _, _ -> DriverDeleteOutcome(DriverDeleteResult.NOT_FOUND) },
        )
        controller.load()
        yield()
        val before = controller.state.value

        repeat(2) {
            controller.deleteDriver(installed.driverId).join()
            val notice = assertIs<DriverNotice.DeleteFailed>(controller.state.value.notice)
            assertEquals(DriverDeleteResult.NOT_FOUND, notice.result)
            assertEquals(0, notice.resetCount)
            controller.dismissNotice(notice)
            assertEquals(before, controller.state.value)
        }
    }

    @Test
    fun failedUninstallReportsOnlyBindingsActuallyReset() = runTest {
        val files = FakeFileStore()
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            deleteInstalled = { _, reset ->
                if (!reset) error("storage unavailable")
                DriverDeleteOutcome(
                    DriverDeleteResult.IO_ERROR,
                    resetPackageNames = listOf("app.one", "app.two"),
                )
            },
        )
        controller.deleteDriver(installed.driverId, resetBindings = true).join()
        val first = assertIs<DriverNotice.DeleteFailed>(controller.state.value.notice)
        assertEquals(DriverDeleteResult.IO_ERROR, first.result)
        assertEquals(2, first.resetCount)
        controller.deleteDriver(installed.driverId).join()
        val second = assertIs<DriverNotice.DeleteFailed>(controller.state.value.notice)
        assertEquals(DriverDeleteResult.IO_ERROR, second.result)
        assertEquals(0, second.resetCount)
        assertFalse(controller.state.value.isBusy)
    }

    @Test
    fun failedRefreshAfterUninstallRetriesOnlyTheList() = runTest {
        val files = FakeFileStore()
        val other = installed.copy(driverId = "driver-b")
        var reads = 0
        var deletes = 0
        val controller = DriversController(
            moduleController = createModuleController(files, ConfigRepository(files), this),
            scope = this,
            listInstalled = {
                when (++reads) {
                    1 -> listOf(installed, other)
                    2 -> error("list unavailable")
                    else -> listOf(other)
                }
            },
            deleteInstalled = { _, _ ->
                deletes++
                DriverDeleteOutcome(DriverDeleteResult.DELETED)
            },
        )
        controller.load()
        yield()
        controller.deleteDriver(installed.driverId).join()
        assertEquals(listOf(other), controller.state.value.drivers)
        assertTrue(controller.state.value.canRetryList)
        assertIs<DriverNotice.RefreshFailed>(controller.state.value.notice)

        controller.refreshDrivers().join()
        assertEquals(1, deletes)
        assertNull(controller.state.value.notice)
        assertEquals(DriverListStatus.FRESH, controller.state.value.listStatus)
        assertFalse(controller.state.value.canRetryList)
    }

    @Test
    fun deletingResetDriverAdoptsPersistedConfigAndRefreshesList() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        val original = ModuleConfig(
            packageSettings = mapOf(
                "com.example.app" to PackageSettings(driverId = installed.driverId),
            ),
        )
        configRepository.update { original }
        val moduleController = createModuleController(files, configRepository, CoroutineScope(coroutineContext))
        moduleController.load()
        yield()
        var currentDrivers = listOf(installed)
        val controller = DriversController(
            moduleController = moduleController,
            scope = CoroutineScope(coroutineContext),
            listInstalled = { currentDrivers },
            deleteInstalled = { _, _ ->
                currentDrivers = emptyList()
                DriverDeleteOutcome(
                    result = DriverDeleteResult.DELETED,
                    updatedConfig = original.copy(packageSettings = emptyMap()),
                    resetPackageNames = listOf("com.example.app"),
                )
            },
        )
        controller.load()
        yield()

        controller.deleteDriver(installed.driverId, resetBindings = true)
        yield()

        assertNull(moduleController.state.value.config.packageSettings["com.example.app"])
        assertTrue(controller.state.value.drivers.isEmpty())
        assertEquals(DriverListStatus.FRESH, controller.state.value.listStatus)
    }

    private fun createModuleController(
        files: FakeFileStore,
        configRepository: ConfigRepository,
        scope: CoroutineScope,
    ): ModuleController = ModuleController(
        configRepository = configRepository,
        moduleRepository = ModuleRepository(files),
        rootEnvironment = { RootEnvironment() },
        toast = {},
        scope = scope,
    )
}
