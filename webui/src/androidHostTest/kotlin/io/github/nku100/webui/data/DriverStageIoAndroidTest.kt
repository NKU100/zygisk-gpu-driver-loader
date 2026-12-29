package io.github.nku100.webui.data

import io.github.nku100.webui.platform.ShellResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.Deflater
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DriverStageIoAndroidTest {
    @Test
    fun readsExactRangesAndRejectsOutOfBounds() = runBlocking {
        withSandbox { cache, source, stage, execute ->
            val bytes = ByteArray(100_003) { (it * 31).toByte() }
            source.writeBytes(bytes)
            withAndroidDriverStageIo(cache, source.path, stage.path, false, execute) { io ->
                assertEquals(bytes.size.toLong(), io.size)
                assertContentEquals(bytes.copyOfRange(65_531, 65_531 + 4_472), io.read(65_531, 4_472))
                assertFailsWith<DriverStoreException> { io.read(bytes.size.toLong() - 1, 2) }
            }
        }
    }

    @Test
    fun inflatesRawDeflateAndRejectsTrailingCompressedBytes() = runBlocking {
        withSandbox { cache, source, stage, execute ->
            val plain = ByteArray(180_000) { (it * 17).toByte() }
            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
            deflater.setInput(plain)
            deflater.finish()
            val compressed = ByteArray(plain.size + 1024)
            val length = deflater.deflate(compressed)
            deflater.end()
            val zipData = compressed.copyOf(length)
            source.writeBytes(zipData)
            withAndroidDriverStageIo(cache, source.path, stage.path, false, execute) { io ->
                val chunks = mutableListOf<ByteArray>()
                io.inflate(0, zipData.size.toLong()) { chunks += it }
                assertContentEquals(plain, chunks.fold(ByteArray(0)) { acc, part -> acc + part })
            }
            source.appendBytes(byteArrayOf(0x55))
            withAndroidDriverStageIo(cache, source.path, stage.path, false, execute) { io ->
                assertFailsWith<DriverStoreException> {
                    io.inflate(0, (zipData.size + 1).toLong()) { }
                }
            }
        }
    }

    @Test
    fun cancellationClosesAndRemovesPrivateCacheWork() = runBlocking {
        withSandbox { cache, source, stage, execute ->
            source.writeBytes(byteArrayOf(1))
            assertFailsWith<CancellationException> {
                withAndroidDriverStageIo(cache, source.path, stage.path, false, execute) { io ->
                    io.openFile("partial.so").useOutput { write(byteArrayOf(7)) }
                    throw CancellationException("test cancellation")
                }
            }
            assertEquals(listOf(source.name), cache.list()!!.toList())
            assertEquals(emptyList(), stage.list()!!.toList())
        }
    }

    @Test
    fun finishCopiesOnlyNamedRegularFilesWithoutOverwriting() = runBlocking {
        withSandbox { cache, source, stage, execute ->
            source.writeBytes(byteArrayOf(1))
            val quotedName = "lib 'quoted' \"\$HOME\" $(printf a) `printf b` !.so"
            val rootCalls = mutableListOf<String>()
            val countedExecute: RootCommand = { command ->
                rootCalls += command
                execute(command)
            }
            withAndroidDriverStageIo(cache, source.path, stage.path, false, countedExecute) { io ->
                io.openFile("meta.json").useOutput { write("metadata".encodeToByteArray()) }
                io.openFile(quotedName).useOutput { write(byteArrayOf(4, 5, 6)) }
                io.finish(listOf("meta.json", quotedName))
            }
            assertEquals(1, rootCalls.size)
            assertEquals("metadata", File(stage, "meta.json").readText())
            assertContentEquals(byteArrayOf(4, 5, 6), File(stage, quotedName).readBytes())

            File(stage, "meta.json").writeText("keep")
            assertFailsWith<DriverStoreException> {
                withAndroidDriverStageIo(cache, source.path, stage.path, false, execute) { io ->
                    io.openFile("meta.json").useOutput { write("replace".encodeToByteArray()) }
                    io.finish(listOf("meta.json"))
                }
            }
            assertEquals("keep", File(stage, "meta.json").readText())
        }
    }

    @Test
    fun rejectsUnsafeNamesAndSymlinkSources() = runBlocking {
        withSandbox { cache, source, stage, execute ->
            source.writeBytes(byteArrayOf(1))
            val namedWithQuote = File(cache, "user's driver.zip")
            assertTrue(source.renameTo(namedWithQuote))
            withAndroidDriverStageIo(cache, namedWithQuote.path, stage.path, false, execute) { io ->
                assertFailsWith<DriverStoreException> { io.openFile("../escape") }
                assertFailsWith<DriverStoreException> { io.openFile("nested/file.so") }
            }
            val link = File(cache, "linked.zip")
            try {
                Files.createSymbolicLink(link.toPath(), namedWithQuote.toPath())
            } catch (_: UnsupportedOperationException) {
                return@withSandbox
            }
            assertFailsWith<DriverStoreException> {
                withAndroidDriverStageIo(cache, link.path, stage.path, false, execute) { }
            }
        }
    }

    @Test
    fun rejectsEmptyArchiveBeforeCreatingAnyOutput() = runBlocking {
        withSandbox { cache, source, stage, execute ->
            source.createNewFile()
            val error = assertFailsWith<DriverStoreException> {
                withAndroidDriverStageIo(cache, source.path, stage.path, false, execute) { error("Unexpected import") }
            }
            assertEquals(DriverArchiveError.INVALID_ZIP, error.code)
            assertEquals(listOf(source.name), cache.list()!!.toList())
        }
    }

    @Test
    fun maximumLibrarySetFitsOneRootCommand() = runBlocking {
        withSandbox { cache, source, stage, _ ->
            source.writeBytes(byteArrayOf(1))
            for (fill in listOf('a', '\'', '$', '"', '`')) {
                val files = List(128) { "lib$it-".padEnd(252, fill) + ".so" } + "meta.json"
                var calls = 0
                val capture: RootCommand = { command ->
                    calls++
                    val length = command.encodeToByteArray().size
                    assertTrue(length < 128 * 1024, "copy command with '$fill' takes $length bytes")
                    ShellResult(0, "", "")
                }
                withAndroidDriverStageIo(cache, source.path, stage.path, false, capture) { io ->
                    files.forEach { io.openFile(it).useOutput { write(byteArrayOf(1)) } }
                    io.finish(files)
                }
                assertEquals(1, calls)
            }
        }
    }

    @Test
    fun copiesRootDownloadAsBinaryAndProtectsAnExistingDestination() = runBlocking {
        withSandbox { cache, _, stage, execute ->
            val download = File(stage, "driver ' (1).zip")
            val payload = ByteArray(265_871) { it.toByte() }
            download.writeBytes(payload)
            val copy = copyRootDownload(download.path, cache, execute) { command, output ->
                ProcessBuilder("sh", "-c", command).redirectOutput(output).start()
            }
            assertContentEquals(payload, copy.readBytes())
            assertFailsWith<DriverStoreException> {
                copyRootDownload(download.path, cache, execute) { _, _ -> error("destination exists") }
            }
            assertContentEquals(payload, copy.readBytes())
            assertContentEquals(payload, download.readBytes())
        }
    }

    @Test
    fun rejectsFailedTruncatedGrowingAndTimedOutRootCopies() = runBlocking {
        withSandbox { cache, _, stage, execute ->
            val download = File(stage, "driver.zip")
            for (command in listOf("printf 1234; exit 1", "printf 123", "printf 12345", "exec sleep 15")) {
                download.writeText("1234")
                val error = assertFailsWith<DriverStoreException> {
                    copyRootDownload(download.path, cache, execute, timeoutMillis = 250) { _, output ->
                        ProcessBuilder("sh", "-c", command).redirectOutput(output).start()
                    }
                }
                assertEquals(DriverArchiveError.TRANSFER_FAILED, error.code)
                assertTrue(cache.list()!!.isEmpty())
                assertEquals("1234", download.readText())
            }
            assertFailsWith<DriverStoreException> {
                copyRootDownload(download.path, cache, execute) { command, output ->
                    download.appendText("5")
                    ProcessBuilder("sh", "-c", command).redirectOutput(output).start()
                }
            }
            assertTrue(cache.list()!!.isEmpty())
        }
    }

    @Test
    fun cancelledRootCopyReapsChildAndRemovesOnlyItsOwnFile() = runBlocking {
        withSandbox { cache, _, stage, execute ->
            val download = File(stage, "driver.zip").apply { writeText("1234") }
            val started = CompletableDeferred<Process>()
            val job = launch {
                copyRootDownload(download.path, cache, execute) { _, output ->
                    ProcessBuilder("sleep", "15").redirectOutput(output).start().also { started.complete(it) }
                }
            }
            val child = started.await()
            job.cancelAndJoin()
            assertTrue(!child.isAlive)
            assertTrue(cache.list()!!.isEmpty())
            assertEquals("1234", download.readText())
        }
    }

    private suspend fun withSandbox(block: suspend (File, File, File, RootCommand) -> Unit) {
        val root = Files.createTempDirectory("driver-stage-android-").toFile()
        val cache = File(root, "cache").apply { mkdir() }
        val source = File(cache, "input.zip")
        val stage = File(root, "stage").apply { mkdir() }
        val userId = commandOutput("id", "-u")
        val groupId = commandOutput("id", "-g")
        val execute: RootCommand = { command ->
            // The host sandbox has neither Android toybox stat nor root ownership; preserve the file operations.
            val hostCommand = command
                .replace("stat -c '%s' -- ", "wc -c < ")
                .replace("chown 0:0", "chown $userId:$groupId")
            val process = ProcessBuilder("sh", "-c", hostCommand).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            ShellResult(process.waitFor(), output, "")
        }
        try {
            block(cache, source, stage, execute)
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun DriverStageOutput.useOutput(block: suspend DriverStageOutput.() -> Unit) {
        try {
            block()
        } finally {
            close()
        }
    }

    private fun commandOutput(vararg command: String): String {
        val process = ProcessBuilder(*command).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        check(process.waitFor() == 0)
        return output
    }
}
