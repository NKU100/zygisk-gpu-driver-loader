package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.platform.ShellResult
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class DriverZipIntegrationTest {
    private fun File.execRoot(command: String): ShellResult {
        val script = command.replace("/data/adb/${ModuleInfo.MODULE_ID}", absolutePath)
        // macOS has flock(2) but does not ship the flock command. Lock the same
        // inherited file descriptor so the parent shell retains the lock.
        val host = """
            if ! command -v flock >/dev/null; then
                flock() { python3 -c 'import fcntl, sys; fcntl.flock(int(sys.argv[1]), fcntl.LOCK_EX)' "$1"; }
            fi
            $script
        """.trimIndent()
        val process = ProcessBuilder("/bin/sh", "-c", host).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val code = process.waitFor()
        return if (code == 0) ShellResult(code, output, "") else ShellResult(code, "", output)
    }

    @Test
    fun removalCanVerifyExactBytesThroughALineBasedBridge() = runBlocking {
        val sandbox = Files.createTempDirectory("gpu-remove-").toFile()
        try {
            val id = "a".repeat(64) + ":arm64-v8a:ab"
            val drivers = File(sandbox, "drivers").apply { mkdir() }
            val index = File(drivers, "index.json")
            val config = File(sandbox, "config.json")
            File(drivers, id).mkdir()
            index.writeText("""[{"driverId":"$id","name":"GPU","libraryName":"lib.so","abi":"arm64-v8a","importedAtEpochMillis":1,"archiveSha256":"a"}]""" + "\r\n")
            config.writeText("""{"enabled":false,"packageSettings":{"app":{"driverId":"$id","note":"keep","extra":1}}}""" + "\n")
            val execute: RootCommand = { command ->
                val result = sandbox.execRoot(command)
                result.copy(stdout = result.stdout.reader().buffered().readLines().joinToString("\n"))
            }
            val result = DriverRepository.deleteStoredAndResetBindings(id, execute)
            assertEquals(DriverDeleteResult.DELETED, result.result)
            assertEquals(PackageSettings(note = "keep"), ConfigRepository.decode(config.readText()).packageSettings["app"])
            assertEquals(false, ConfigRepository.decode(config.readText()).enabled)
            assertEquals(true, config.readText().contains("\"extra\": 1"))
            assertEquals("[]", index.readText())
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun failedRootWriteRemovesStageWithoutChangingIndex() = runBlocking {
        val sandbox = Files.createTempDirectory("gpu-failed-import-").toFile()
        val target = File(sandbox, "drivers").apply { mkdir() }
        val index = File(target, "index.json").apply { writeText("[]") }
        val stageName = ".stage-aabbccdd"
        val stage = File(target, stageName).apply { mkdir() }
        val meta = "{\"libraryName\":\"libtest.so\",\"abi\":\"arm64-v8a\"}".encodeToByteArray()
        val library = arm64ElfHeader()
        File(stage, "meta.json").writeBytes(meta)
        File(stage, "libtest.so").writeBytes(library)
        try {
            val execute: RootCommand = { command ->
                val injected = if (command.contains("sha256sum") && command.contains("libtest.so"))
                    "$command; exit 9" else command
                sandbox.execRoot(injected)
            }
            val staged = DriverStagedImport("b".repeat(64),
                listOf(DriverFileInfo("meta.json", true), DriverFileInfo("libtest.so", true)),
                DriverRepository.parseMeta(meta.decodeToString()),
                mapOf("meta.json" to Sha256.digestHex(meta), "libtest.so" to Sha256.digestHex(library)), stageName)
            val result = DriverRepository.publishStaged(staged, 1L, execute)
            assertEquals(DriverArchiveError.STORAGE_ERROR, assertIs<DriverImportResult.Rejected>(result).error)
            assertEquals("[]", index.readText())
            assertEquals(listOf("index.json"), target.listFiles()!!.map { it.name })
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun batchesRootWritesWithoutChangingPublishedBytes() = runBlocking {
        val sandbox = Files.createTempDirectory("gpu-batched-import-").toFile()
        val target = File(sandbox, "drivers")
        val library = ByteArray(12 * 12288 + 17) { (it * 37).toByte() }
        byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2, 1, 1).copyInto(library)
        library[16] = 3; library[17] = 0
        library[18] = 183.toByte(); library[19] = 0
        byteArrayOf(1, 0, 0, 0).copyInto(library, 20)
        library[52] = 64; library[53] = 0
        val meta = "{\"libraryName\":\"libtest.so\",\"abi\":\"arm64-v8a\"}".encodeToByteArray()
        val stageName = ".stage-11223344"
        val stage = File(target, stageName).apply { mkdirs() }
        File(stage, "meta.json").writeBytes(meta)
        File(stage, "libtest.so").writeBytes(library)
        val commands = mutableListOf<String>()
        try {
            val execute: RootCommand = { command ->
                commands += command
                sandbox.execRoot(command)
            }
            val staged = DriverStagedImport("a".repeat(64),
                listOf(DriverFileInfo("meta.json", true), DriverFileInfo("libtest.so", true)),
                DriverRepository.parseMeta(meta.decodeToString()),
                mapOf("meta.json" to Sha256.digestHex(meta), "libtest.so" to Sha256.digestHex(library)), stageName)
            val result = DriverRepository.publishStaged(staged, 1L, execute)
            val accepted = assertIs<DriverImportResult.Accepted>(result)
            assertContentEquals(library, File(target, "${accepted.driver.driverId}/libtest.so").readBytes())
            assertEquals(0, commands.count { it.contains("base64 -d") && it.contains(".stage-") })
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun importsOriginalArchivesThroughProductionPublisher() = runBlocking {
        val supplied = System.getenv("GPU_DRIVER_TEST_ZIPS")
        assumeTrue("Provide local driver ZIP paths to run the opt-in integration test", !supplied.isNullOrBlank())
        for (path in supplied!!.split(File.pathSeparator)) {
            val archive = File(path)
            val sandbox = Files.createTempDirectory("gpu-zip-import-").toFile()
            val target = File(sandbox, "drivers")
            val execute: RootCommand = { command ->
                sandbox.execRoot(command)
            }
            ZipFile(archive).use { zip ->
                val entries = zip.entries().asSequence().map { DriverFileInfo(it.name, !it.isDirectory) }.toList()
                val metadata = DriverRepository.parseMeta(zip.getInputStream(zip.getEntry("meta.json")).bufferedReader().readText())
                val hash = Sha256.digestHex(archive.readBytes())
                val stageName = ".stage-${hash.take(32)}"
                val stage = File(target, stageName).apply { mkdirs() }
                val stagedFiles = entries.filter { it.isRegularFile && (it.path == "meta.json" || it.path.endsWith(".so")) }.associate { entry ->
                    val bytes = zip.getInputStream(zip.getEntry(entry.path)).use { it.readBytes() }
                    File(stage, entry.path).writeBytes(bytes)
                    entry.path to bytes
                }
                val staged = DriverStagedImport(hash, entries, metadata,
                    stagedFiles.mapValues { Sha256.digestHex(it.value) }, stageName)
                val result = DriverRepository.publishStaged(staged, 1L, execute)
                val accepted = assertIs<DriverImportResult.Accepted>(result)
                assertEquals("arm64-v8a", accepted.driver.abi)
                val published = File(target, accepted.driver.driverId)
                for (entry in entries.filter { it.path == "meta.json" || it.path.endsWith(".so") }) {
                    assertContentEquals(zip.getInputStream(zip.getEntry(entry.path)).use { it.readBytes() },
                        File(published, entry.path).readBytes())
                }
                assertEquals(accepted.driver.driverId, DriverRepository.readIndex(execute).single().driverId)
                println("Verified original ZIP ${archive.name}: ${published.absolutePath}")
            }
            if (System.getenv("GPU_DRIVER_KEEP_TEST_OUTPUT") != "true") sandbox.deleteRecursively()
        }
    }
}
