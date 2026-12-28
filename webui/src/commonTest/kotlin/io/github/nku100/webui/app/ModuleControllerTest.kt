package io.github.nku100.webui.app

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.data.ConfigRepository
import io.github.nku100.webui.data.FileStore
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.data.ModuleRepository
import io.github.nku100.webui.data.PackageSettings
import io.github.nku100.webui.platform.RootEnvironment
import io.github.nku100.webui.platform.RootImplementation
import io.github.nku100.webui.ui.screen.settings.UpdateChannel
import io.github.nku100.webui.ui.theme.ThemeMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModuleControllerTest {
    private class FakeFileStore(
        val files: MutableMap<String, String> = mutableMapOf(),
        var failWrites: Boolean = false,
    ) : FileStore {
        override suspend fun exists(path: String): Boolean = path in files

        override suspend fun read(path: String): String =
            files[path] ?: error("Missing file: $path")

        override suspend fun write(path: String, content: String) {
            if (failWrites) error("write failed")
            files[path] = content
        }
    }

    private val moduleProp = """
        name=Sample Module
        version=v1.0.0
        author=Sample Author
        updateJson=https://github.com/example/sample/releases/latest/download/update.json
    """.trimIndent()

    @Test
    fun slowRootProbeDoesNotBlockOrOverwriteEditsAfterConfigLoads() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val repository = ConfigRepository(files)
        val original = ModuleConfig(themeMode = "DARK", targetPackages = listOf("com.example.keep"))
        repository.save(original)
        val pendingRoot = CompletableDeferred<RootEnvironment>()
        val controller = ModuleController(repository, ModuleRepository(files), { pendingRoot.await() }, {}, this)

        controller.load()
        yield()
        controller.toggleTargetPackage("com.example.new", true)
        yield()
        val beforeRoot = repository.load()
        pendingRoot.complete(RootEnvironment())
        yield()

        val expected = original.copy(targetPackages = listOf("com.example.keep", "com.example.new"))
        assertEquals(expected, beforeRoot)
        assertEquals(expected, controller.state.value.config)
    }

    @Test
    fun loadPublishesConfigMetadataRootAndChannel() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        configRepository.save(
            ModuleConfig(
                targetPackages = listOf("com.example.app"),
                enabled = false,
                themeMode = "DARK",
            ),
        )
        val environment = RootEnvironment(true, RootImplementation.KERNEL_SU, "v3.3.2")
        val controller = createController(
            files = files,
            configRepository = configRepository,
            environment = environment,
            scope = CoroutineScope(coroutineContext),
        )

        controller.load()
        yield()

        val state = controller.state.value
        assertEquals(listOf("com.example.app"), state.config.targetPackages)
        assertEquals(false, state.config.enabled)
        assertEquals(ThemeMode.DARK, state.themeMode)
        assertEquals(environment, state.rootEnvironment)
        assertEquals("Sample Module", state.moduleMetadata.name)
        assertEquals("v1.0.0", state.moduleMetadata.version)
        assertEquals("Sample Author", state.moduleMetadata.author)
        assertEquals(UpdateChannel.STABLE, state.updateChannel)
        assertTrue(state.updateChannelVisible)
        assertFalse(state.isLoading)
        assertTrue(state.hasLoaded)
    }

    @Test
    fun throwableLoadFailureFinishesLoadingAndRefreshRecovers() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val environment = RootEnvironment(true, RootImplementation.KERNEL_SU, "v3.3.2")
        var bridgeAvailable = false
        val controller = ModuleController(
            configRepository = ConfigRepository(files),
            moduleRepository = ModuleRepository(files),
            rootEnvironment = {
                if (!bridgeAvailable) throw Throwable("bridge unavailable")
                environment
            },
            toast = {},
            scope = CoroutineScope(coroutineContext),
        )

        controller.load()
        yield()

        val failed = controller.state.value
        assertFalse(failed.isLoading)
        assertTrue(failed.hasLoaded)
        assertTrue(failed.loadError?.contains("bridge unavailable") == true)

        bridgeAvailable = true
        controller.refreshRoot()
        yield()

        assertEquals(environment, controller.state.value.rootEnvironment)
        assertNull(controller.state.value.loadError)
    }

    @Test
    fun configSaveFailureRestoresPreviousConfigAndToasts() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        configRepository.save(ModuleConfig(enabled = true, pageScale = 1f))
        val toasts = mutableListOf<String>()
        val controller = createController(
            files = files,
            configRepository = configRepository,
            toasts = toasts,
            scope = CoroutineScope(coroutineContext),
        )
        controller.load()
        yield()
        files.failWrites = true

        controller.setEnabled(false)
        yield()

        assertTrue(controller.state.value.config.enabled)
        assertEquals(1, toasts.size)
        assertTrue(toasts.single().contains("Failed to save config"))
    }

    @Test
    fun channelWriteFailureRestoresPreviousChannelAndToasts() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        configRepository.save(ModuleConfig())
        val toasts = mutableListOf<String>()
        val controller = createController(
            files = files,
            configRepository = configRepository,
            toasts = toasts,
            scope = CoroutineScope(coroutineContext),
        )
        controller.load()
        yield()
        files.failWrites = true

        controller.setUpdateChannel(UpdateChannel.BETA)
        yield()

        assertEquals(UpdateChannel.STABLE, controller.state.value.updateChannel)
        assertTrue(controller.state.value.updateChannelVisible)
        assertEquals(1, toasts.size)
        assertTrue(toasts.single().contains("Failed to update channel"))
    }

    @Test
    fun clearingNotesRemovesOnlyProfilesWithoutADriverAndKeepsHookState() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val repository = ConfigRepository(files)
        val original = ModuleConfig(
            targetPackages = listOf("app.note"),
            packageSettings = mapOf(
                "app.note" to PackageSettings(note = "remove"),
                "app.bound" to PackageSettings(driverId = "driver-a", note = "remove"),
                "app.legacy" to PackageSettings(),
            ),
        )
        repository.save(original)
        val controller = createController(files, repository, scope = this)
        controller.load()
        yield()

        controller.savePackageSettings("app.note", PackageSettings())
        controller.savePackageSettings("app.bound", PackageSettings())
        yield()

        val expected = original.copy(
            packageSettings = mapOf(
                "app.bound" to PackageSettings(driverId = "driver-a"),
                "app.legacy" to PackageSettings(),
            ),
        )
        assertEquals(expected, controller.state.value.config)
        assertEquals(expected, repository.load())
    }

    @Test
    fun targetToggleAndPackageSettingsPersistThroughConfigRepository() = runTest {
        val files = FakeFileStore(mutableMapOf(ModuleInfo.MODULE_PROP_PATH to moduleProp))
        val configRepository = ConfigRepository(files)
        configRepository.save(ModuleConfig())
        val controller = createController(
            files = files,
            configRepository = configRepository,
            scope = CoroutineScope(coroutineContext),
        )
        controller.load()
        yield()

        controller.toggleTargetPackage("com.example.app", true)
        yield()
        assertEquals(listOf("com.example.app"), controller.state.value.config.targetPackages)
        assertEquals(listOf("com.example.app"), configRepository.load().targetPackages)

        val settings = PackageSettings(note = "note")
        controller.savePackageSettings("com.example.app", settings)
        yield()
        assertEquals(settings, controller.state.value.config.packageSettings["com.example.app"])
        assertEquals(settings, configRepository.load().packageSettings["com.example.app"])
    }

    private fun createController(
        files: FakeFileStore,
        configRepository: ConfigRepository,
        environment: RootEnvironment = RootEnvironment(),
        toasts: MutableList<String> = mutableListOf(),
        scope: CoroutineScope,
    ): ModuleController = ModuleController(
        configRepository = configRepository,
        moduleRepository = ModuleRepository(files),
        rootEnvironment = { environment },
        toast = toasts::add,
        scope = scope,
    )
}
