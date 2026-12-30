package io.github.nku100.webui.app

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.data.ConfigRepository
import io.github.nku100.webui.data.DriverDeleteOutcome
import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.TestConfigFileStore
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.data.ModuleRepository
import io.github.nku100.webui.data.PackageSettings
import io.github.nku100.webui.platform.RootEnvironment
import io.github.nku100.webui.ui.screen.drivers.DriverListStatus
import io.github.nku100.webui.ui.screen.drivers.DriverSourceActionError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriversControllerTest {
    private class FakeFileStore(
        val files: MutableMap<String, String> = mutableMapOf(),
        var failWrites: Boolean = false,
        val writeGate: CompletableDeferred<Unit>? = null,
    ) : TestConfigFileStore() {
        override suspend fun exists(path: String): Boolean = path in files

        override suspend fun read(path: String): String =
            files[path] ?: error("Missing file: $path")

        override suspend fun write(path: String, content: String) {
            writeGate?.await()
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
    fun immediateDriverSelectionPreservesTheLatestNote() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val disk = ConfigRepository(files)
        val moduleController = createModuleController(files, disk, this)
        moduleController.load()
        yield()
        val controller = DriversController(moduleController, this, listInstalled = { listOf(installed) })
        controller.load()
        yield()
        val latest = PackageSettings(driverId = "another", note = "other client")
        disk.update { it.copy(packageSettings = mapOf("com.example.app" to latest)) }
        controller.setPackageDriver("com.example.app", installed.driverId)
        yield()
        val expected = latest.copy(driverId = installed.driverId)
        assertEquals(expected, disk.load().packageSettings["com.example.app"])
        assertEquals(expected, moduleController.packageSettings("com.example.app"))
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
    fun driverBindingIsValidatedAndSurvivesNoteEdits() = runTest {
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

        moduleController.savePackageSettings("com.example.app", PackageSettings(), PackageSettings(note = "keep"))
        yield()

        val saved = configRepository.load().packageSettings.getValue("com.example.app")
        assertEquals(installed.driverId, saved.driverId)
        assertEquals("keep", saved.note)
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
        assertFalse(controller.removeDriverRepository("Example/Drivers"))
        assertEquals(DriverSourceActionError.SAVE_FAILED, controller.state.value.sourceActionError)
        assertEquals(savedRepositories, controller.state.value.repositories)
        assertTrue("Example/Drivers" in moduleController.state.value.config.driverRepositories.orEmpty())
    }

    @Test
    fun deletingResetDriverAdoptsPersistedConfigAndRefreshesList() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        val original = ModuleConfig(
            packageSettings = mapOf(
                "com.example.app" to PackageSettings(driverId = installed.driverId, note = "keep"),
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
                    updatedConfig = original.copy(
                        packageSettings = mapOf(
                            "com.example.app" to PackageSettings(note = "keep"),
                        ),
                    ),
                    resetPackageNames = listOf("com.example.app"),
                )
            },
        )
        controller.load()
        yield()

        controller.deleteDriver(installed.driverId, resetBindings = true)
        yield()

        val binding = moduleController.state.value.config.packageSettings.getValue("com.example.app")
        assertEquals("", binding.driverId)
        assertEquals("keep", binding.note)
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
