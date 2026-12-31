package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.platform.ShellResult
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DriverRepositoryMutationTest {
    @Test
    fun duplicateImportRejectsMissingOrChangedDependency() {
        for (missing in listOf(true, false)) {
            val shell = InMemoryRootShell()
            val dependencies = mapOf("notgsl.so" to arm64ElfHeader())
            val first = assertIs<DriverImportResult.Accepted>(completed {
                publish(shell, 'a', 1L, extraLibraries = dependencies)
            })
            val path = "${shell.root}/${first.driver.driverId}/notgsl.so"
            if (missing) shell.files.remove(path) else shell.files[path] = arm64ElfHeader() + byteArrayOf(1)
            val result = completed { publish(shell, 'a', 2L, extraLibraries = dependencies) }
            assertEquals(DriverArchiveError.STORAGE_ERROR, assertIs<DriverImportResult.Rejected>(result).error)
            assertEquals(1L, shell.index().single().importedAtEpochMillis)
            assertFalse(shell.directories.any { it.startsWith("${shell.root}/.stage-") })
        }
    }

    @Test
    fun metadataCannotOverrideWrongElfArchitectureOrLibraryType() {
        for (header in listOf(
            arm64ElfHeader().apply { this[4] = 1 },
            arm64ElfHeader().apply { this[5] = 2 },
            arm64ElfHeader().apply { this[16] = 2 },
            arm64ElfHeader().apply { this[18] = 0x3e },
            arm64ElfHeader().copyOf(63),
        )) {
            val shell = InMemoryRootShell()
            val result = completed { publish(shell, 'a', 1L, libraryBytes = header) }
            assertEquals(DriverArchiveError.UNSUPPORTED_ABI, assertIs<DriverImportResult.Rejected>(result).error)
            assertTrue(shell.index().isEmpty())
        }
    }
    @Test
    fun importsBundledDependencyWithoutChangingItsBytes() {
        val shell = InMemoryRootShell()
        val dependency = arm64ElfHeader() + byteArrayOf(7, 8, 9)
        val result = completed { publish(shell, 'a', 1L, extraLibraries = mapOf("notgsl.so" to dependency)) }
        val driver = assertIs<DriverImportResult.Accepted>(result).driver
        kotlin.test.assertContentEquals(dependency, shell.files["${shell.root}/${driver.driverId}/notgsl.so"])
    }

    @Test
    fun invalidBundledDependencyCannotPublishDriver() {
        val shell = InMemoryRootShell()
        val result = completed { publish(shell, 'a', 1L, extraLibraries = mapOf("notgsl.so" to byteArrayOf(1))) }
        assertEquals(DriverArchiveError.UNSUPPORTED_ABI, assertIs<DriverImportResult.Rejected>(result).error)
        assertTrue(shell.index().isEmpty())
    }
    @Test
    fun invalidElfCannotPublishEvenWhenMetadataClaimsArm64() {
        val shell = InMemoryRootShell()
        val result = completed { publish(shell, 'a', 1L, libraryBytes = byteArrayOf(1, 2, 3)) }
        assertEquals(DriverArchiveError.UNSUPPORTED_ABI, assertIs<DriverImportResult.Rejected>(result).error)
        assertTrue(shell.index().isEmpty())
        assertFalse(shell.directories.any { it.startsWith("${shell.root}/.stage-") })
    }

    @Test
    fun detectsArm64FromLibraryWithNoMetadataAbi() {
        val shell = InMemoryRootShell()
        val result = completed { publish(shell, 'a', 1L, includeAbi = false) }
        assertEquals("arm64-v8a", assertIs<DriverImportResult.Accepted>(result).driver.abi)
        assertEquals(1, shell.index().size)
    }

    @Test
    fun importReReadsIndexAfterAnotherImportPublishes() {
        val shell = InMemoryRootShell()
        var resumeFirst: Continuation<Unit>? = null
        val first = start { publish(shell, 'a', 100L) { suspendCoroutine { resumeFirst = it } } }
        assertFalse(first.finished)

        val second = completed { publish(shell, 'b', 200L) }
        assertIs<DriverImportResult.Accepted>(second)
        assertNotNull(resumeFirst).resume(Unit)

        assertIs<DriverImportResult.Accepted>(first.value())
        assertEquals(setOf(second.driver.driverId, (first.value() as DriverImportResult.Accepted).driver.driverId),
            shell.index().map { it.driverId }.toSet())
    }

    @Test
    fun importDoesNotRestoreADeletedRecordFromItsOldSnapshot() {
        val shell = InMemoryRootShell()
        val existing = completed { publish(shell, 'c', 50L) } as DriverImportResult.Accepted
        var resumeImport: Continuation<Unit>? = null
        val pending = start { publish(shell, 'a', 100L) { suspendCoroutine { resumeImport = it } } }
        assertEquals(DriverDeleteResult.DELETED,
            completed { DriverRepository.deleteStored(existing.driver.driverId, shell::exec) })
        assertNotNull(resumeImport).resume(Unit)

        val imported = assertIs<DriverImportResult.Accepted>(pending.value())
        assertEquals(listOf(imported.driver.driverId), shell.index().map { it.driverId })
    }

    @Test
    fun existingFinalDirectoryIsNeverOverwritten() {
        val shell = InMemoryRootShell()
        val info = accepted('a')
        shell.directories += "${shell.root}/${info.driverId}"

        val result = completed { publish(shell, 'a', 100L) }

        assertEquals(DriverArchiveError.STORAGE_ERROR, assertIs<DriverImportResult.Rejected>(result).error)
        assertTrue(shell.index().isEmpty())
        assertTrue(shell.directories.contains("${shell.root}/${info.driverId}"))
        assertFalse(shell.directories.any { it.startsWith("${shell.root}/${info.driverId}/.stage-") })
    }

    @Test
    fun publishesStagedFilesWithoutBase64Writes() {
        val shell = InMemoryRootShell()
        val library = arm64ElfHeader() + byteArrayOf(3, 5, 7)

        val result = completed { publish(shell, 'a', 1L, libraryBytes = library) }

        val driver = assertIs<DriverImportResult.Accepted>(result).driver
        assertContentEquals(library, shell.files["${shell.root}/${driver.driverId}/liba.so"])
        assertFalse(shell.commands.any { it.contains("base64 -d") && it.contains(".stage-") })
    }

    @Test
    fun duplicateStagedImportPreservesStoredRecord() {
        val shell = InMemoryRootShell()
        val first = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 1234L) }).driver

        val duplicate = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 9999L) }).driver

        assertEquals(first, duplicate)
        assertEquals(listOf(first), completed { DriverRepository.listStored(shell::exec) })
        assertEquals(1, shell.index().size)
    }

    @Test
    fun importStoresSourceAndDuplicateBackfillsOnlyMissingSource() {
        val shell = InMemoryRootShell()
        val local = DriverImportSource(
            kind = DriverImportSourceKind.LOCAL_ZIP,
            fileName = "Turnip.zip",
        )
        val first = assertIs<DriverImportResult.Accepted>(
            completed { publish(shell, 'a', 1234L, source = local) },
        ).driver

        assertEquals(local, first.source)
        assertEquals(local, shell.index().single().source)

        val online = DriverImportSource(
            kind = DriverImportSourceKind.ONLINE_RELEASE,
            repository = "owner/drivers",
            releaseTag = "v2",
        )
        val duplicate = assertIs<DriverImportResult.Accepted>(
            completed { publish(shell, 'a', 9999L, source = online) },
        ).driver

        assertEquals(first, duplicate)
        assertEquals(1234L, shell.index().single().importedAtEpochMillis)
        assertEquals(local, shell.index().single().source)
    }

    @Test
    fun duplicateImportBackfillsUnknownSourceWithoutChangingImportTime() {
        val shell = InMemoryRootShell()
        val first = assertIs<DriverImportResult.Accepted>(
            completed { publish(shell, 'a', 1234L) },
        ).driver
        assertEquals(DriverImportSourceKind.UNKNOWN, first.source.kind)

        val source = DriverImportSource(
            kind = DriverImportSourceKind.ONLINE_RELEASE,
            repository = "owner/drivers",
            releaseTag = "v1",
        )
        val duplicate = assertIs<DriverImportResult.Accepted>(
            completed { publish(shell, 'a', 9999L, source = source) },
        ).driver

        assertEquals(1234L, duplicate.importedAtEpochMillis)
        assertEquals(source, duplicate.source)
        assertEquals(1234L, shell.index().single().importedAtEpochMillis)
        assertEquals(source, shell.index().single().source)
    }

    @Test
    fun legacyIndexWithoutSourceDecodesAsUnknown() {
        val shell = InMemoryRootShell()
        val first = assertIs<DriverImportResult.Accepted>(
            completed { publish(shell, 'a', 1L) },
        ).driver
        val oldJson = """[{"driverId":"${first.driverId}","name":"Driver a","libraryName":"liba.so","abi":"arm64-v8a","importedAtEpochMillis":1,"archiveSha256":"${"a".repeat(64)}"}]"""
        shell.files["${shell.root}/index.json"] = oldJson.encodeToByteArray()

        val stored = completed { DriverRepository.listStored(shell::exec) }.single()

        assertEquals(DriverImportSourceKind.UNKNOWN, stored.source.kind)
    }

    @Test
    fun stagedFileHashMismatchIsRejected() {
        val shell = InMemoryRootShell()
        val staged = staged(shell, 'a', libraryBytes = arm64ElfHeader(), corruptLibraryHash = true)

        val result = completed { DriverRepository.publishStaged(staged, 1L, shell::exec) }

        assertEquals(DriverArchiveError.TRANSFER_FAILED, assertIs<DriverImportResult.Rejected>(result).error)
        assertTrue(shell.index().isEmpty())
        assertFalse(shell.directories.any { it == "${shell.root}/${staged.stageName}" })
    }

    @Test
    fun failedStagedImportPreservesIndexAndBindings() {
        val shell = InMemoryRootShell()
        val existing = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'b', 4L) }).driver
        val config = ModuleConfig(packageSettings = mapOf("example.app" to PackageSettings(driverId = existing.driverId)))
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(config).encodeToByteArray()
        val candidate = staged(shell, 'a')
        shell.failOn = { it.startsWith("mv ") && it.endsWith("'${shell.root}/index.json'") }

        val result = completed { DriverRepository.publishStaged(candidate, 5L, shell::exec) }

        assertEquals(DriverArchiveError.STORAGE_ERROR, assertIs<DriverImportResult.Rejected>(result).error)
        assertEquals(listOf(existing.driverId), shell.index().map { it.driverId })
        assertEquals(config, Json.decodeFromString<ModuleConfig>(shell.text(ModuleInfo.CONFIG_PATH)))
        assertFalse("${shell.root}/${accepted('a').driverId}" in shell.directories)
        assertFalse(shell.directories.any { it == "${shell.root}/${candidate.stageName}" })
    }

    @Test
    fun failedIndexRenameRemovesOnlyOwnedStage() {
        val shell = InMemoryRootShell()
        val candidate = staged(shell, 'a')
        val unrelatedStage = "${shell.root}/.stage-deadbeef"
        shell.directories += unrelatedStage
        shell.files["$unrelatedStage/keep.txt"] = byteArrayOf(1, 2, 3)
        shell.failOn = { it.startsWith("mv ") && it.endsWith("'${shell.root}/index.json'") }

        val result = completed { DriverRepository.publishStaged(candidate, 1L, shell::exec) }

        assertEquals(DriverArchiveError.STORAGE_ERROR, assertIs<DriverImportResult.Rejected>(result).error)
        assertFalse("${shell.root}/${candidate.stageName}" in shell.directories)
        assertTrue(unrelatedStage in shell.directories)
        assertTrue("$unrelatedStage/keep.txt" in shell.files)
        assertTrue(shell.index().isEmpty())
    }

    @Test
    fun failedIndexPublicationDoesNotExposeIncompleteImport() {
        val shell = InMemoryRootShell()
        val driverId = accepted('a').driverId
        shell.failOn = { it.startsWith("mv ") && it.endsWith("'${shell.root}/index.json'") }

        val result = completed { publish(shell, 'a', 100L) }

        assertEquals(DriverArchiveError.STORAGE_ERROR, assertIs<DriverImportResult.Rejected>(result).error)
        assertTrue(shell.index().isEmpty())
        assertFalse("${shell.root}/$driverId" in shell.directories)
        assertFalse(shell.directories.any { it.startsWith("${shell.root}/.stage-") })
    }

    @Test
    fun failedDeleteIndexPublicationRestoresDirectoryAndOldIndex() {
        val shell = InMemoryRootShell()
        val driver = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 100L) }).driver
        shell.failOn = { it.startsWith("mv ") && it.endsWith("'${shell.root}/index.json'") }

        val result = completed { DriverRepository.deleteStored(driver.driverId, shell::exec) }

        assertEquals(DriverDeleteResult.IO_ERROR, result)
        assertEquals(listOf(driver.driverId), shell.index().map { it.driverId })
        assertTrue("${shell.root}/${driver.driverId}" in shell.directories)
    }

    @Test
    fun newAndDuplicateImportReturnPersistedMetadata() {
        val shell = InMemoryRootShell()
        val first = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 1234L) })
        val duplicate = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 9999L) })

        assertEquals(1234L, first.driver.importedAtEpochMillis)
        assertEquals("a".repeat(64), first.driver.archiveSha256)
        assertEquals(first.driver, duplicate.driver)
        assertEquals(first.driver, completed { DriverRepository.listStored(shell::exec) }.single())
    }

    @Test
    fun deleteWaitsForAtomicConfigSaveThenRefusesBoundDriver() {
        val shell = InMemoryRootShell()
        val imported = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 1L) })
        val binding = ModuleConfig(packageSettings = mapOf("example.app" to PackageSettings(driverId = imported.driver.driverId)))
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(ModuleConfig()).encodeToByteArray()
        shell.pauseOn = { it.startsWith("mv ") && it.endsWith("'${ModuleInfo.CONFIG_PATH}'") }
        val saving = start {
            RepositoryMutationGuard.mutate { publishReset(shell.text(ModuleInfo.CONFIG_PATH), binding, shell::exec) }
        }
        assertFalse(saving.finished)
        assertEquals("", Json.decodeFromString<ModuleConfig>(shell.text(ModuleInfo.CONFIG_PATH)).packageSettings["example.app"]?.driverId.orEmpty())

        val deleting = start { DriverRepository.deleteStored(imported.driver.driverId, shell::exec) }
        assertFalse(deleting.finished)
        shell.resume()

        saving.value()
        assertEquals(DriverDeleteResult.BOUND, deleting.value())
        assertEquals(imported.driver.driverId,
            Json.decodeFromString<ModuleConfig>(shell.text(ModuleInfo.CONFIG_PATH)).packageSettings.getValue("example.app").driverId)
        assertEquals(listOf(imported.driver.driverId), shell.index().map { it.driverId })
    }

    @Test
    fun anotherClientBindingADriverDuringRemovalPreventsTheDelete() {
        val shell = InMemoryRootShell()
        val imported = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 1L) }).driver
        val binding = ModuleConfig(packageSettings = mapOf("example.app" to PackageSettings(driverId = imported.driverId)))
        shell.pauseOn = { it.startsWith("printf ") && it.contains("/.index-") }
        val deletion = start { DriverRepository.deleteStored(imported.driverId, shell::exec) }
        assertFalse(deletion.finished)
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(binding).encodeToByteArray()
        shell.resume()

        assertTrue(deletion.value() != DriverDeleteResult.DELETED)
        assertEquals(binding, ConfigRepository.decode(shell.text(ModuleInfo.CONFIG_PATH)))
        assertEquals(listOf(imported), completed { DriverRepository.listStored(shell::exec) })
    }

    @Test
    fun anotherClientEditingANoteDuringResetCannotLoseIt() {
        val shell = InMemoryRootShell()
        val imported = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 1L) }).driver
        val binding = PackageSettings(driverId = imported.driverId)
        fun note(value: String) = ModuleConfig(packageSettings = mapOf("example.app" to binding.copy(note = value)))
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(note("before")).encodeToByteArray()
        shell.pauseOn = { it.startsWith("printf ") && it.contains("config.json.tmp-") }
        val deletion = start { DriverRepository.deleteStoredAndResetBindings(imported.driverId, shell::exec) }
        assertFalse(deletion.finished)
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(note("after")).encodeToByteArray()
        shell.resume()

        assertTrue(deletion.value().result != DriverDeleteResult.DELETED)
        assertEquals(note("after"), ConfigRepository.decode(shell.text(ModuleInfo.CONFIG_PATH)))
        assertEquals(listOf(imported), completed { DriverRepository.listStored(shell::exec) })
    }

    @Test
    fun deleteWithResetClearsEveryBindingAndPreservesOtherPackageSettings() {
        val shell = InMemoryRootShell()
        val imported = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 1L) })
        val original = ModuleConfig(
            enabled = false,
            targetPackages = listOf("example.active", "example.driverOnly"),
            packageSettings = mapOf(
                "example.active" to PackageSettings(driverId = imported.driver.driverId, note = "active"),
                "example.inactive" to PackageSettings(driverId = imported.driver.driverId, note = "inactive"),
                "example.driverOnly" to PackageSettings(driverId = imported.driver.driverId),
                "example.legacy" to PackageSettings(),
                "example.other" to PackageSettings(driverId = "other-driver", note = "untouched"),
            ),
        )
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(original).encodeToByteArray()

        val outcome = completed {
            DriverRepository.deleteStoredAndResetBindings(imported.driver.driverId, shell::exec)
        }

        val expected = original.copy(
            packageSettings = mapOf(
                "example.active" to PackageSettings(note = "active"),
                "example.inactive" to PackageSettings(note = "inactive"),
                "example.legacy" to PackageSettings(),
                "example.other" to PackageSettings(driverId = "other-driver", note = "untouched"),
            ),
        )
        assertEquals(DriverDeleteResult.DELETED, outcome.result)
        assertEquals(setOf("example.active", "example.inactive", "example.driverOnly"), outcome.resetPackageNames.toSet())
        assertEquals(expected, outcome.updatedConfig)
        assertEquals(expected, Json.decodeFromString<ModuleConfig>(shell.text(ModuleInfo.CONFIG_PATH)))
        assertTrue(shell.index().isEmpty())
    }

    @Test
    fun resetBindingsNormalizesDuplicateTargetPackagesInReturnedAndSavedConfig() {
        val shell = InMemoryRootShell()
        val imported = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 1L) })
        val original = ModuleConfig(
            targetPackages = listOf("example.active", "example.other", "example.active"),
            packageSettings = mapOf(
                "example.active" to PackageSettings(driverId = imported.driver.driverId, note = "keep"),
            ),
        )
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(original).encodeToByteArray()

        val outcome = completed {
            DriverRepository.deleteStoredAndResetBindings(imported.driver.driverId, shell::exec)
        }

        val expected = original.copy(
            targetPackages = listOf("example.active", "example.other"),
            packageSettings = mapOf("example.active" to PackageSettings(note = "keep")),
        )
        assertEquals(DriverDeleteResult.DELETED, outcome.result)
        assertEquals(expected, outcome.updatedConfig)
        assertEquals(expected, Json.decodeFromString<ModuleConfig>(shell.text(ModuleInfo.CONFIG_PATH)))
        assertTrue(shell.index().isEmpty())
    }

    @Test
    fun failedConfigWriteAbortsDeleteAndKeepsBindings() {
        val shell = InMemoryRootShell()
        val imported = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 1L) })
        val original = ModuleConfig(packageSettings = mapOf(
            "example.app" to PackageSettings(driverId = imported.driver.driverId),
        ))
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(original).encodeToByteArray()
        shell.failOn = { it.startsWith("mv ") && it.endsWith("'${ModuleInfo.CONFIG_PATH}'") }

        val outcome = completed {
            DriverRepository.deleteStoredAndResetBindings(imported.driver.driverId, shell::exec)
        }

        assertEquals(DriverDeleteResult.IO_ERROR, outcome.result)
        assertEquals(emptyList(), outcome.resetPackageNames)
        assertEquals(null, outcome.updatedConfig)
        assertEquals(original, Json.decodeFromString<ModuleConfig>(shell.text(ModuleInfo.CONFIG_PATH)))
        assertEquals(listOf(imported.driver.driverId), shell.index().map { it.driverId })
    }

    @Test
    fun failedDriverRemovalKeepsSuccessfulSystemDriverResetVisible() {
        val shell = InMemoryRootShell()
        val imported = assertIs<DriverImportResult.Accepted>(completed { publish(shell, 'a', 1L) })
        val original = ModuleConfig(packageSettings = mapOf(
            "example.app" to PackageSettings(driverId = imported.driver.driverId, note = "keep"),
        ))
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(original).encodeToByteArray()
        shell.failOn = { it.startsWith("mv ") && it.endsWith("'${shell.root}/index.json'") }

        val outcome = completed {
            DriverRepository.deleteStoredAndResetBindings(imported.driver.driverId, shell::exec)
        }

        val updated = original.copy(packageSettings = mapOf(
            "example.app" to PackageSettings(note = "keep"),
        ))
        assertEquals(DriverDeleteResult.IO_ERROR, outcome.result)
        assertEquals(listOf("example.app"), outcome.resetPackageNames)
        assertEquals(updated, outcome.updatedConfig)
        assertEquals(updated, Json.decodeFromString<ModuleConfig>(shell.text(ModuleInfo.CONFIG_PATH)))
        assertEquals(listOf(imported.driver.driverId), shell.index().map { it.driverId })
    }

    @Test
    fun failedConfigRenamePreservesPreviouslyPublishedConfig() {
        val shell = InMemoryRootShell()
        val original = ModuleConfig(enabled = false)
        shell.files[ModuleInfo.CONFIG_PATH] = Json.encodeToString(original).encodeToByteArray()
        shell.failOn = { it.startsWith("mv ") && it.endsWith("'${ModuleInfo.CONFIG_PATH}'") }

        val result = start {
            RepositoryMutationGuard.mutate {
                publishReset(shell.text(ModuleInfo.CONFIG_PATH), ModuleConfig(enabled = true), shell::exec)
            }
        }.result

        assertTrue(result?.isFailure == true)
        assertEquals(original, Json.decodeFromString<ModuleConfig>(shell.text(ModuleInfo.CONFIG_PATH)))
        assertFalse(shell.files.keys.any { it.startsWith("${ModuleInfo.CONFIG_PATH}.tmp-") })
    }

    private suspend fun publish(
        shell: InMemoryRootShell,
        suffix: Char,
        importedAt: Long,
        libraryBytes: ByteArray = arm64ElfHeader(),
        includeAbi: Boolean = true,
        extraLibraries: Map<String, ByteArray> = emptyMap(),
        source: DriverImportSource = DriverImportSource(),
        pause: suspend () -> Unit = {},
    ): DriverImportResult {
        val staged = staged(shell, suffix, libraryBytes, includeAbi, extraLibraries)
        pause()
        return DriverRepository.publishStaged(staged, importedAt, shell::exec, source)
    }

    private fun staged(
        shell: InMemoryRootShell,
        suffix: Char,
        libraryBytes: ByteArray = arm64ElfHeader(),
        includeAbi: Boolean = true,
        extraLibraries: Map<String, ByteArray> = emptyMap(),
        corruptLibraryHash: Boolean = false,
    ): DriverStagedImport {
        val library = "lib$suffix.so"
        val meta = """{"name":"Driver $suffix","libraryName":"$library"${if (includeAbi) ",\"abi\":\"arm64-v8a\"" else ""}}"""
        val metadata = mapOf("name" to "Driver $suffix", "libraryName" to library) +
            if (includeAbi) mapOf("abi" to "arm64-v8a") else emptyMap()
        val contents = mapOf("meta.json" to meta.encodeToByteArray(), library to libraryBytes) + extraLibraries
        val entries = contents.keys.map { DriverFileInfo(it, true) }
        val stageName = shell.seedStage(contents)
        val hashes = contents.mapValues { Sha256.digestHex(it.value) }.toMutableMap()
        if (corruptLibraryHash) hashes[library] = "0".repeat(64)
        return DriverStagedImport(suffix.toString().repeat(64), entries, metadata, hashes, stageName)
    }

    private fun accepted(suffix: Char): DriverInfo =
        (DriverArchivePolicy.validate(suffix.toString().repeat(64),
            listOf(DriverFileInfo("meta.json", true), DriverFileInfo("lib$suffix.so", true)),
            mapOf("libraryName" to "lib$suffix.so", "abi" to "arm64-v8a")) as DriverImportResult.Accepted).driver

    private class Pending<T> {
        var result: Result<T>? = null
        val finished get() = result != null
        fun value(): T = requireNotNull(result).getOrThrow()
    }

    private fun <T> start(block: suspend () -> T): Pending<T> = Pending<T>().also { pending ->
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { pending.result = result }
        })
    }

    private fun <T> completed(block: suspend () -> T): T = start(block).value()
}

private class InMemoryRootShell {
    val root = "/data/adb/${ModuleInfo.MODULE_ID}/drivers"
    private val indexPath = "$root/index.json"
    val files = mutableMapOf<String, ByteArray>()
    val directories = mutableSetOf(root)
    val commands = mutableListOf<String>()
    var pauseOn: ((String) -> Boolean)? = null
    var failOn: ((String) -> Boolean)? = null
    private var blocked: Continuation<Unit>? = null
    private var stageCounter = 0
    private val quoted = Regex("'([^']*)'")

    fun text(path: String) = files.getValue(path).decodeToString()
    fun index(): List<DriverRecord> = files[indexPath]?.decodeToString()?.let { Json.decodeFromString<List<DriverRecord>>(it) } ?: emptyList()
    fun resume() { requireNotNull(blocked).also { blocked = null }.resume(Unit) }

    fun seedStage(contents: Map<String, ByteArray>): String {
        val stageName = ".stage-${(++stageCounter).toString(16)}"
        val stagePath = "$root/$stageName"
        directories += stagePath
        contents.forEach { (name, bytes) -> files["$stagePath/$name"] = bytes }
        return stageName
    }

    suspend fun exec(command: String): ShellResult {
        commands += command
        if (pauseOn?.invoke(command) == true) {
            pauseOn = null
            suspendCoroutine<Unit> { blocked = it }
        }
        if (failOn?.invoke(command) == true) return ShellResult(1, "", "injected failure")
        val args = quoted.findAll(command).map { it.groupValues[1] }.toList()
        fun ok(stdout: String = "") = ShellResult(0, stdout, "")
        fun failed() = ShellResult(1, "", "missing or occupied")
        return when {
            "flock 9" in command -> execLocked(command)
            command.startsWith("umask 077; : > ") -> { files[args[0]] = byteArrayOf(); ok() }
            command.startsWith("if [ -f ") && "base64 <" in command -> ok(files[args.first()]?.let { Base64.encode(it) } ?: "missing")
            command.contains(" && cat ") -> files[args.first()]?.decodeToString()?.let(::ok) ?: failed()
            command.startsWith("mkdir -p ") -> {
                directories += args[0]
                if (!directories.add(args[1])) failed() else ok()
            }
            command.startsWith(": > ") -> { files[args[0]] = byteArrayOf(); ok() }
            command.startsWith("printf '%s' ") -> {
                val path = args.last()
                files[path] = files.getValue(path) + Base64.decode(args[1])
                ok()
            }
            command.contains(" && sha256sum ") -> {
                val results = command.split(" && printf '!' && ").map { check ->
                    val path = quoted.find(check)!!.groupValues[1]
                    val bytes = files[path] ?: return failed()
                    val header = if (" && od -An " in check) {
                        bytes.take(64).joinToString(" ") { it.toUByte().toString(16).padStart(2, '0') }
                    } else ""
                    "${Sha256.digestHex(bytes)}  -\n$header"
                }
                ok(results.joinToString("!"))
            }
            command.startsWith("root='$root'\n") -> ok(args.drop(1).chunked(2).joinToString("") { (id, library) ->
                if ("$root/$id/meta.json" in files && "$root/$id/$library" in files) "1" else "0"
            })
            command.startsWith("test -f ") && " && mv " in command ->
                if (args[0] in files) move(args[1], args[2]) else failed()
            command.startsWith("test -f ") -> if (args.all { it in files }) ok() else failed()
            command.startsWith("test -d ") -> if (args.first() in directories) ok() else failed()
            command.startsWith("test -e ") -> if (args.first() in directories || args.first() in files) ok() else failed()
            command.startsWith("test ! -e ") -> if (args.first() in directories || args.first() in files) failed() else ok()
            command.startsWith("if [ -e ") -> {
                if (command.contains("rm -rf")) {
                    remove(args.last())
                    ok()
                } else {
                    val destination = args.last()
                    if (destination in directories || destination in files) failed() else move(args[2], destination)
                }
            }
            command.startsWith("mv ") -> move(args[0], args[1])
            command.startsWith("rm -rf ") || command.startsWith("if [ -d ") -> {
                val path = args.first()
                remove(path)
                ok()
            }
            command.startsWith("rm -f ") -> { files.remove(args[0]); ok() }
            else -> error("Unexpected shell command: $command")
        }
    }

    private fun remove(path: String) {
        directories.removeAll { it == path || it.startsWith("$path/") }
        files.keys.removeAll { it == path || it.startsWith("$path/") }
    }

    private suspend fun execLocked(command: String): ShellResult {
        for (line in command.lineSequence().map { it.trim() }) {
            val args = quoted.findAll(line).map { it.groupValues[1] }.toList()
            when {
                line.startsWith("hash=$(sha256sum ") -> {
                    if (files[args[0]]?.let { Sha256.digestHex(it) } != args[1]) {
                        return ShellResult(STALE_SNAPSHOT, "", "changed")
                    }
                }
                line.startsWith("[ ! -s ") -> {
                    if (files[args[0]]?.isNotEmpty() == true) return ShellResult(STALE_SNAPSHOT, "", "created")
                }
                line.startsWith("test ! -e ") && (args[0] in files || args[0] in directories) -> {
                    val code = if (line.endsWith("exit $STALE_SNAPSHOT")) STALE_SNAPSHOT else 1
                    return ShellResult(code, "", "occupied")
                }
                line.startsWith("mv ") || line.startsWith("if [ -e ") || line.startsWith("test -f ") -> {
                    val result = exec(line.substringBefore(" || { ").substringBefore(" || exit "))
                    if (result.errno != 0) {
                        if (" || { " in line) exec(line.substringAfter(" || { ").substringBefore("; exit"))
                        return result
                    }
                }
            }
        }
        return ShellResult(0, "", "")
    }

    private fun move(from: String, to: String): ShellResult {
        if (from in files) {
            files[to] = files.remove(from)!!
            return ShellResult(0, "", "")
        }
        if (from !in directories || to in directories) return ShellResult(1, "", "missing or occupied")
        val movedDirectories = directories.filter { it == from || it.startsWith("$from/") }
        val movedFiles = files.filterKeys { it.startsWith("$from/") }
        movedDirectories.forEach { directories.remove(it) }
        movedFiles.keys.forEach { files.remove(it) }
        movedDirectories.forEach { directories += to + it.removePrefix(from) }
        movedFiles.forEach { (path, bytes) -> files[to + path.removePrefix(from)] = bytes }
        return ShellResult(0, "", "")
    }
}
