package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.platform.ShellResult
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DriverZipIntegrationTest {
    @Test
    fun removalCanVerifyExactBytesThroughALineBasedBridge() = runBlocking {
        sandbox {
            val id = "a".repeat(64) + ":arm64-v8a:ab"
            val config = File(temp, "config.json")
            File(root, id).mkdir()
            index.writeText("""[{"driverId":"$id","name":"GPU","libraryName":"lib.so","abi":"arm64-v8a","importedAtEpochMillis":1,"archiveSha256":"a"}]""" + "\r\n")
            config.writeText("""{"enabled":false,"packageSettings":{"app":{"driverId":"$id","note":"keep","extra":1}}}""" + "\n")
            val lineBridge: RootCommand = { command ->
                val result = execute(command)
                result.copy(stdout = result.stdout.reader().buffered().readLines().joinToString("\n"))
            }
            val result = DriverRepository.deleteStoredAndResetBindings(id, lineBridge)
            assertEquals(DriverDeleteResult.DELETED, result.result)
            assertTrue(ConfigRepository.decode(config.readText()).configuredPackages().isEmpty())
            assertTrue(config.readText().contains("\"note\": \"keep\""))
            assertEquals(false, ConfigRepository.decode(config.readText()).enabled)
            assertEquals(true, config.readText().contains("\"extra\": 1"))
            assertEquals("[]", index.readText())
        }
    }

    @Test
    fun stagesPublishesAndReimportsWithoutReplacingFilesOrProvenance() = runBlocking {
        sandbox {
            val first = assertIs<DriverImportResult.Accepted>(importArchive()).driver
            verifyPublished(first)
            val indexBytes = index.readBytes()
            val repeated = assertIs<DriverImportResult.Accepted>(
                importArchive(time = 2L, source = DriverImportSource(DriverImportSourceKind.ONLINE_RELEASE, "owner/repo", "v2")),
            )
            assertEquals(first, repeated.driver)
            assertContentEquals(indexBytes, index.readBytes())
            assertEquals(1L, first.importedAtEpochMillis)
            assertEquals("source name.zip", first.source.fileName)
            assertTrue(commands.none { "dalvikvm" in it || "DriverHelper" in it || "source name.zip" in it })
            assertFalse(commands.any { "base64 -d" in it && ".stage-" in it })
            val installed = File(root, first.driverId + "/libtest.so")
            installed.appendText("changed")
            val rejected = assertIs<DriverImportResult.Rejected>(importArchive())
            assertEquals(DriverArchiveError.STORAGE_ERROR, rejected.error)
            assertTrue(installed.readBytes().takeLast(7).toByteArray().decodeToString() == "changed")
            assertContentEquals(indexBytes, index.readBytes())
            assertClean()
        }
    }

    @Test
    fun concurrentImportKeepsTheWinnersFilesAndProvenance() = runBlocking {
        sandbox {
            val first = assertIs<DriverImportResult.Accepted>(importArchive()).driver
            val installed = File(root, first.driverId)
            val savedIndex = index.readBytes()
            val winner = File(temp, "winner")
            val winnerIndex = File(temp, "winner.json")
            check(installed.renameTo(winner))
            check(index.renameTo(winnerIndex))

            // The other process wins at the last unprotected point before publication.
            rewriteShell = { command ->
                if (".stage-" in command && "mv " in command && winner.exists()) {
                    val operation = if ("flock 9" in command) "flock 9" else "mv "
                    val publish = "mv '$winner' '$installed' && mv '$winnerIndex' '$index'"
                    command.replaceFirst(operation, "$publish && $operation")
                } else command
            }
            val second = importArchive(
                time = 2L,
                source = DriverImportSource(DriverImportSourceKind.ONLINE_RELEASE, "owner/repo", "v2"),
            )
            assertFalse(winner.exists())
            assertEquals(listOf(first), DriverRepository.listStored(execute))
            verifyPublished(first)
            assertContentEquals(savedIndex, index.readBytes())
            assertEquals(first, assertIs<DriverImportResult.Accepted>(second).driver)
            assertEquals(first, assertIs<DriverImportResult.Accepted>(importArchive(time = 3L)).driver)
            assertClean()
        }
    }

    @Test
    fun batchesStagedAndInstalledFileChecksWithoutMixingFileNamesIntoResults() = runBlocking {
        sandbox(dependencies = listOf("lib !'helper.so", "libother.so")) {
            val driver = assertIs<DriverImportResult.Accepted>(importArchive()).driver
            verifyPublished(driver)
            assertEquals(1, commands.count { "sha256sum" in it })

            commands.clear()
            assertEquals(driver, assertIs<DriverImportResult.Accepted>(importArchive(time = 2L)).driver)
            assertEquals(2, commands.count { "sha256sum" in it })
            assertClean()
        }
    }

    @Test
    fun rejectsDamageInTheLastBatchAndPreservesTheInstalledDriver() = runBlocking {
        sandbox(dependencies = (1..7).map { "libdep$it.so" }) {
            val driver = assertIs<DriverImportResult.Accepted>(importArchive()).driver
            assertEquals(2, commands.count { "sha256sum" in it })
            val savedIndex = index.readBytes()
            intercept = { command ->
                if ("sha256sum" in command && ".stage-" in command && "libdep7.so" in command) {
                    File(stage, "libdep7.so").appendText("changed")
                }
                null
            }
            assertRejected(DriverArchiveError.TRANSFER_FAILED)
            assertContentEquals(savedIndex, index.readBytes())
            verifyPublished(driver)
            assertClean()
        }
    }

    @Test
    fun rejectsSymlinkInTheMiddleOfABatchEvenWhenItsContentsMatch() = runBlocking {
        sandbox(dependencies = listOf("last.so")) {
            intercept = { command ->
                if ("sha256sum" in command && "libtest.so" in command) {
                    val library = File(stage, "libtest.so").toPath()
                    val copy = Files.move(library, File(temp, "copy").toPath())
                    Files.createSymbolicLink(library, copy)
                }
                null
            }
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertFalse(index.exists())
            assertClean()
        }
    }

    @Test
    fun rejectsMissingBatchResultsEvenWhenTheShellReportsSuccess() = runBlocking {
        sandbox {
            intercept = { command ->
                if ("sha256sum" in command) ShellResult(0, "", "") else null
            }
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertFalse(index.exists())
            assertClean()
        }
    }

    @Test
    fun duplicateMayFillMissingSourceWithoutChangingTime() = runBlocking {
        sandbox {
            val anonymous = assertIs<DriverImportResult.Accepted>(importArchive(source = DriverImportSource())).driver
            assertEquals(DriverImportSourceKind.UNKNOWN, anonymous.source.kind)
            val updated = assertIs<DriverImportResult.Accepted>(importArchive(time = 999L)).driver
            assertEquals(anonymous.driverId, updated.driverId)
            assertEquals(anonymous.importedAtEpochMillis, updated.importedAtEpochMillis)
            assertEquals("source name.zip", updated.source.fileName)
            assertEquals(updated, DriverRepository.readIndex(execute).single().info())
            assertClean()
        }
    }

    @Test
    fun noOwnershipOnStageCollisionOrSymlinkedRoot() = runBlocking {
        sandbox {
            val kept = File(stage, "other").apply { checkNotNull(parentFile).mkdirs(); writeText("keep") }
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertEquals("keep", kept.readText())
            assertTrue(stage.renameTo(File(temp, "other")))
            Files.createSymbolicLink(stage.toPath(), File(temp, "other").toPath())
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertTrue(Files.isSymbolicLink(stage.toPath()))
            assertTrue(stage.delete())
            assertTrue(root.delete())
            Files.createSymbolicLink(root.toPath(), File(temp, "other").toPath())
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertEquals("keep", File(root, "other").readText())
            assertEquals(3, commands.size)
        }
    }

    @Test
    fun cancellationAndInvalidDigestLeaveExistingIndexAndNoTemporaryFiles() = runBlocking {
        sandbox {
            index.writeText("[]")
            assertFailsWith<CancellationException> {
                importArchive(onProgress = { if (it.completedBytes > 0) throw CancellationException("mid-entry") })
            }
            assertClean()
            assertFailsWith<CancellationException> {
                DriverRepository.stageAndPublish("abc", 1L, execute, DriverImportSource()) {
                    throw CancellationException("before staging")
                }
            }
            val rejected = assertIs<DriverImportResult.Rejected>(importArchive(hash = "0".repeat(64)))
            assertEquals(DriverArchiveError.INVALID_ARCHIVE_HASH, rejected.error)
            assertEquals("[]", index.readText())
            assertClean()
        }
    }

    @Test
    fun failedCopyTimeoutAndIndexReplacementDoNotPublish() = runBlocking {
        for (failure in listOf("copy", "timeout", "index")) sandbox {
            index.writeText("[]")
            var injected = false
            intercept = { command ->
                if ((failure == "copy" && "chown 0:0" in command) ||
                    (failure == "timeout" && "sha256sum" in command) ||
                    (failure == "index" && "mv -T " in command && "index.json" in command)
                ) {
                    injected = true
                    if (failure == "copy") File(stage, "partial").writeText("no space")
                    ShellResult(if (failure == "timeout") -1 else 9, "", failure)
                } else null
            }
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertTrue(injected)
            assertEquals("[]", index.readText())
            assertEquals(listOf("index.json"), root.listFiles()!!.map { it.name })
            assertClean()
        }
    }

    @Test
    fun listsCompleteDriversInOrderWithOneIndexReadAndTwoBatches() = runBlocking {
        sandbox {
            val records = seedDrivers(100, "GPU's 测试 $(echo name).so")
            check(File(root, records[0].driverId + "/meta.json").delete())
            check(File(root, records[63].driverId + "/" + records[63].libraryName).delete())
            check(File(root, records[64].driverId + "/meta.json").delete())
            val installed = DriverRepository.listStored { command ->
                val result = execute(command)
                result.copy(stdout = result.stdout.removeSuffix("\n"))
            }
            val expected = records.subList(1, 63) + records.drop(65)
            assertEquals(expected.map { it.info() }, installed)
            assertEquals(3, commands.size)
        }
    }

    @Test
    fun listingBoundsEachCommandByEncodedBytesEvenForLongFileNames() = runBlocking {
        sandbox {
            val records = seedDrivers(64, "驱".repeat(20) + ".so")
            assertEquals(records.map { it.info() }, DriverRepository.listStored(execute))
            assertEquals(3, commands.size)
            assertTrue(commands.all { it.encodeToByteArray().size <= 16 * 1024 })
        }
    }

    @Test
    fun listingRejectsAnOversizedRecordBeforePassingItToTheShell() = runBlocking {
        sandbox {
            val driver = seedDrivers(1).single()
            index.writeText(Json.encodeToString(listOf(driver.copy(libraryName = "x".repeat(16 * 1024)))))
            val failure = assertFailsWith<DriverStoreException> { DriverRepository.listStored(execute) }
            assertEquals(DriverArchiveError.STORAGE_ERROR, failure.code)
            assertEquals(1, commands.size)
        }
    }

    @Test
    fun listingRejectsBrokenSecondBatchWithoutReturningPartialResults() = runBlocking {
        sandbox {
            seedDrivers(66)
            for (reply in listOf(
                ShellResult(-1, "11", "timeout"),
                ShellResult(0, "1", ""),
                ShellResult(0, "110", ""),
                ShellResult(0, "1x", ""),
            )) {
                commands.clear()
                intercept = { if (commands.size == 3) reply else null }
                val failure = assertFailsWith<DriverStoreException> { DriverRepository.listStored(execute) }
                assertEquals(DriverArchiveError.STORAGE_ERROR, failure.code)
                assertEquals(3, commands.size)
            }
        }
    }

    @Test
    fun listingSkipsUnsafeRecordsBeforeIssuingFileChecks() = runBlocking {
        sandbox {
            val driver = seedDrivers(1).single()
            index.writeText(Json.encodeToString(listOf(
                driver.copy(abi = "x86"),
                driver.copy(driverId = "../invalid"),
                driver.copy(libraryName = "../other.so"),
            )))
            assertTrue(DriverRepository.listStored(execute).isEmpty())
            assertEquals(1, commands.size)
        }
    }

    @Test
    fun listingDistinguishesAnUnavailableCheckFromAMissingLibrary() = runBlocking {
        sandbox {
            val driver = assertIs<DriverImportResult.Accepted>(importArchive()).driver
            assertEquals(listOf(driver), DriverRepository.listStored(execute))
            for (reply in listOf(ShellResult(-1, "", "timeout"), ShellResult(1, "", "denied"), ShellResult(0, "", ""))) {
                intercept = { command -> if ("libtest.so" in command) reply else null }
                val failure = assertFailsWith<DriverStoreException> { DriverRepository.listStored(execute) }
                assertEquals(DriverArchiveError.STORAGE_ERROR, failure.code)
            }
            intercept = { null }
            assertEquals(listOf(driver), DriverRepository.listStored(execute))
            check(File(root, driver.driverId + "/libtest.so").delete())
            assertTrue(DriverRepository.listStored(execute).isEmpty())
            assertEquals(driver, DriverRepository.readIndex(execute).single().info())
        }
    }

    @Test
    fun refusesADirectoryInPlaceOfTheIndexBeforePublishing() = runBlocking {
        sandbox {
            check(index.mkdir())
            val existing = File(index, "existing").apply { writeText("keep") }
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertEquals(listOf(index), root.listFiles()!!.toList())
            assertEquals(listOf(existing), index.listFiles()!!.toList())
            assertEquals("keep", existing.readText())
            assertClean()
        }
    }

    @Test
    fun rejectsLinkedAndEmptyIndexesInsteadOfTreatingThemAsNew() = runBlocking {
        sandbox {
            val target = File(temp, "registry")
            Files.createSymbolicLink(index.toPath(), target.toPath())
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertFalse(target.exists())
            target.writeText("[]")
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertTrue(Files.isSymbolicLink(index.toPath()))
            assertEquals("[]", target.readText())
            Files.delete(index.toPath())
            index.writeText("")
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertEquals("", index.readText())
            assertEquals(listOf(index), root.listFiles()!!.toList())
            assertClean()
        }
    }

    @Test
    fun rollsBackIfTheIndexBecomesADirectoryAfterTheInitialRead() = runBlocking {
        sandbox {
            intercept = { command ->
                if ("mv " in command && ".stage-" in command) check(index.mkdir())
                null
            }
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertTrue(index.isDirectory)
            assertTrue(index.listFiles()!!.isEmpty())
            assertEquals(listOf(index), root.listFiles()!!.toList())
            assertClean()
        }
    }

    @Test
    fun lostPublicationReplyDoesNotOrphanTheDriver() = runBlocking {
        sandbox {
            loseMoveReply { ".stage-" in it }
            val driver = assertIs<DriverImportResult.Accepted>(importArchive()).driver
            verifyPublished(driver)
            assertEquals(driver, assertIs<DriverImportResult.Accepted>(importArchive(time = 2L)).driver)
            assertClean()
        }
    }

    @Test
    fun indexRenameFailureRollsBackOnlyTheNewDirectory() = runBlocking {
        sandbox {
            // Block the index rename only after the stage has actually moved.
            val swap = "mv -T '$root/.index-"
            rewriteShell = { command ->
                command.replaceFirst(swap, "test ! -e '$stage' && mkdir '$index'\n$swap")
            }
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            assertTrue(index.isDirectory)
            assertTrue(index.listFiles()!!.isEmpty())
            assertEquals(listOf(index), root.listFiles()!!.toList())
            assertClean()
        }
    }

    @Test
    fun lostIndexMoveReplyDuringSourceBackfillPreservesPublishedFiles() = runBlocking {
        sandbox {
            val original = assertIs<DriverImportResult.Accepted>(importArchive(source = DriverImportSource())).driver
            loseMoveReply { "index.json" in it }
            val driver = assertIs<DriverImportResult.Accepted>(importArchive(time = 2L)).driver
            assertEquals(original.importedAtEpochMillis, driver.importedAtEpochMillis)
            assertEquals("source name.zip", driver.source.fileName)
            verifyPublished(driver)
            assertClean()
        }
    }

    @Test
    fun uncertainIndexMoveNeverDeletesThePublishedDirectory() = runBlocking {
        sandbox {
            loseMoveReply {
                if ("index.json" !in it) return@loseMoveReply false
                intercept = { command ->
                    if (command.startsWith("rm ")) null else ShellResult(-1, "", "root offline")
                }
                true
            }
            assertRejected(DriverArchiveError.STORAGE_ERROR)
            intercept = { null }
            val record = DriverRepository.readIndex(execute).single()
            verifyPublished(record.info())
            assertEquals(record.info(), assertIs<DriverImportResult.Accepted>(importArchive()).driver)
            assertClean()
        }
    }

    @Test
    fun detectsChangesAfterBatchCopyBeforePublishing() = runBlocking {
        sandbox {
            index.writeText("[]")
            intercept = { command ->
                if ("sha256sum" in command && "libtest.so" in command) File(stage, "libtest.so").appendText("changed")
                null
            }
            assertRejected(DriverArchiveError.TRANSFER_FAILED)
            assertEquals("[]", index.readText())
            assertClean()
        }
    }

    @Test
    fun cleanupFailureCannotRejectACommittedImport() = runBlocking {
        sandbox {
            intercept = { command ->
                if (command.startsWith("rm -") && index.exists()) error("cleanup failed")
                null
            }
            val accepted = assertIs<DriverImportResult.Accepted>(importArchive())
            verifyPublished(accepted.driver)
            assertClean()
        }
    }

    @Test
    fun importsOriginalArchivesThroughProductionPublisher() = runBlocking {
        val supplied = System.getenv("GPU_DRIVER_TEST_ZIPS")
        assumeTrue("Provide local driver ZIP paths to run the opt-in integration test", !supplied.isNullOrBlank())
        for (path in supplied!!.split(File.pathSeparator)) sandbox(File(path)) {
            val accepted = assertIs<DriverImportResult.Accepted>(importArchive(), path)
            verifyPublished(accepted.driver)
            assertClean()
            println("Verified original ZIP $path with driver ID " + accepted.driver.driverId)
        }
    }

    private suspend fun sandbox(
        original: File? = null,
        dependencies: List<String> = emptyList(),
        block: suspend Sandbox.() -> Unit,
    ) {
        val temp = Files.createTempDirectory("driver-import-").toFile().canonicalFile
        try {
            Sandbox(temp, original, dependencies).block()
        } finally {
            if (original == null || System.getenv("GPU_DRIVER_KEEP_TEST_OUTPUT") != "true") temp.deleteRecursively()
            else println("Retained published driver in $temp")
        }
    }

    private class Sandbox(val temp: File, original: File?, dependencies: List<String>) {
        val root = File(temp, "drivers").apply { mkdir() }
        private val cache = File(temp, "app cache").apply { mkdir() }
        private val archive = File(cache, "Driver O'Brien.zip")
        val index = File(root, "index.json")
        val stage = File(root, ".stage-abc")
        val commands = mutableListOf<String>()
        var intercept: (String) -> ShellResult? = { null }
        var rewriteShell: (String) -> String = { it }
        private var loseReply: ((String) -> Boolean)? = null

        fun loseMoveReply(matches: (String) -> Boolean) {
            loseReply = { command -> "mv " in command && matches(command) }
        }

        init {
            if (original != null) original.copyTo(archive)
            else ZipOutputStream(archive.outputStream()).use { zip ->
                fun add(path: String, bytes: ByteArray) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                add("meta.json", """{"libraryName":"libtest.so","abi":"arm64-v8a"}""".encodeToByteArray())
                add("libtest.so", arm64ElfHeader() + kotlin.random.Random(42).nextBytes(155_503))
                for (name in dependencies) add(name, arm64ElfHeader() + name.encodeToByteArray())
                add("docs/note", "extra".encodeToByteArray())
            }
        }

        val execute: RootCommand = { command ->
            commands += command
            intercept(command) ?: run {
                // Execute the production shell in a private sandbox without changing host file ownership.
                val mapped = command
                    .replace("/data/adb/${ModuleInfo.MODULE_ID}", temp.absolutePath)
                    .replace("stat -c '%s' -- ", "wc -c < ")
                    .replace("chown 0:0", ":")
                    .let(rewriteShell)
                // Exercise the real descriptor lock on macOS, which lacks the flock CLI and mv -T.
                val hostCommand = if (System.getProperty("os.name").orEmpty().startsWith("Mac")) {
                    """
                    flock() { python3 -c 'import fcntl, sys; fcntl.flock(int(sys.argv[1]), fcntl.LOCK_EX)' "$1"; }
                    mv() {
                      if [ "$1" = -T ]; then shift; test ! -d "$2" || return 1; fi
                      command mv "$@"
                    }
                    $mapped
                    """.trimIndent()
                } else mapped
                val process = ProcessBuilder("/bin/sh", "-c", hostCommand).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                if (exit == 0 && loseReply?.invoke(command) == true) {
                    loseReply = null
                    ShellResult(-1, "", "lost reply after successful move")
                } else ShellResult(exit, output, "")
            }
        }

        fun seedDrivers(count: Int, library: String = "libtest.so"): List<DriverRecord> {
            val suffix = library.encodeToByteArray().toHexString()
            val records = List(count) { i ->
                val hash = i.toString(16).padStart(64, '0')
                val id = "$hash:arm64-v8a:$suffix"
                val dir = File(root, id)
                check(dir.mkdir())
                File(dir, "meta.json").writeText("{}")
                File(dir, library).writeText("")
                DriverRecord(id, "GPU $i", library, "arm64-v8a", i.toLong(), hash)
            }
            index.writeText(Json.encodeToString(records))
            return records
        }

        suspend fun importArchive(
            time: Long = 1L,
            source: DriverImportSource = DriverImportSource(DriverImportSourceKind.LOCAL_ZIP, fileName = "source name.zip"),
            hash: String? = null,
            onProgress: (DriverImportProgress) -> Unit = {},
        ): DriverImportResult = DriverRepository.stageAndPublish("abc", time, execute, source) { dir ->
            withAndroidDriverStageIo(cache, archive.path, dir, execute) {
                DriverStager.stage(it, dir.substringAfterLast('/'), hash, onProgress)
            }
        }

        suspend fun assertRejected(error: DriverArchiveError) {
            assertEquals(error, assertIs<DriverImportResult.Rejected>(importArchive()).error)
        }

        suspend fun verifyPublished(driver: DriverInfo) {
            val digest = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).toHexString()
            assertEquals(digest, driver.archiveSha256)
            assertEquals(digest + ":arm64-v8a:" + driver.libraryName.encodeToByteArray().toHexString(), driver.driverId)
            val published = File(root, driver.driverId)
            ZipFile(archive).use { zip ->
                val files = zip.entries().asSequence().filter {
                    !it.isDirectory && '/' !in it.name && (it.name == "meta.json" || it.name.endsWith(".so"))
                }.toList()
                assertEquals(files.map { it.name }.toSet(), published.list()!!.toSet())
                for (file in files) {
                    assertContentEquals(zip.getInputStream(file).use { it.readBytes() }, File(published, file.name).readBytes())
                }
            }
            assertEquals(driver, DriverRepository.readIndex(execute).single().info())
        }

        fun assertClean() {
            assertTrue(loseReply == null, "Expected a successful move to lose its reply")
            assertTrue(root.listFiles()!!.none { it.name.startsWith('.') })
            assertEquals(listOf(archive), cache.listFiles()!!.toList())
        }
    }
}
