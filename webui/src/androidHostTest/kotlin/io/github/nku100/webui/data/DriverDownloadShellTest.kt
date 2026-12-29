package io.github.nku100.webui.data

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriverDownloadShellTest {
    @Test
    fun launcherReturnsBeforeDownloaderExitsAndCancelStopsChild() {
        withDownload { paths ->
            val runner = shell(paths.start(), paths).trim()
            assertTrue(runner.matches(Regex("[0-9]+")))
            eventually { Files.exists(paths.pid) }
            val child = Files.readString(paths.pid).trim()
            assertTrue(alive(child))

            shell(paths.cancel("0"), paths)

            eventually { !alive(child) }
            assertFalse(Files.exists(paths.pid))
            assertFalse(Files.exists(Path.of("${paths.pid}.runner")))
            assertFalse(Files.exists(paths.status))
        }
    }

    @Test
    fun downloadCommandUsesDriverHelperInsteadOfShellDownloaders() {
        withDownload { paths ->
            val command = paths.start(assetSize = 17)

            assertTrue(command.contains("driver-helper.dex"))
            assertTrue(command.contains("io.github.nku100.gpudriver.DriverHelper"))
            assertTrue(command.contains("CLASSPATH='"))
            assertTrue(command.contains("/system/bin/app_process"))
            assertTrue(command.contains("'download'"))
            assertTrue(command.contains("'https://github.com/owner/repo/releases/download/v1/driver.zip'"))
            assertTrue(command.contains("'${paths.root}'"))
            assertTrue(command.contains("'a1'"))
            assertTrue(command.contains("'17'"))
            assertFalse(command.contains("dalvikvm"))
            assertFalse(command.contains("curl"))
            assertFalse(command.contains("wget"))
            assertFalse(command.contains("/proc/self/limits"))
        }
    }

    @Test
    fun refusesToStartWhenAnotherDownloadOwnsAnyOfTheTemporaryPaths() {
        withDownload { paths ->
            val runner = paths.root.resolve(".download-a1.pid.runner")
            for (item in listOf(paths.download, paths.partial, paths.status, paths.pid, runner)) {
                Files.writeString(item, "keep")
                shell("if ${paths.start()}; then exit 1; fi", paths)
                assertEquals("keep", Files.readString(item))
                Files.delete(item)
            }
            Files.createSymbolicLink(paths.download, paths.root.resolve("absent"))
            shell("if ${paths.start()}; then exit 1; fi", paths)
            assertTrue(Files.isSymbolicLink(paths.download))
        }
    }

    @Test
    fun cancelBeforeChildStartsDoesNotLeaveDownloaderOrStatus() {
        withDownload { paths ->
            val delayedStart = paths.start().replace("TERM INT; ", "TERM INT; sleep 1; ")
            val runner = shell(delayedStart, paths).trim()
            shell(paths.cancel("0"), paths)

            eventually { !alive(runner) }
            assertFalse(Files.exists(paths.pid))
            assertFalse(Files.exists(paths.status))
            assertFalse(Files.exists(paths.download))
        }
    }

    @Test
    fun successfulHelperMarksDownloadDone() {
        withDownload { paths ->
            paths.installFakeAppProcess(
                """
                #!/bin/sh
                root="${'$'}5"
                nonce="${'$'}6"
                expected="${'$'}7"
                dd if=/dev/zero of="${'$'}root/.download-${'$'}nonce.zip" bs=1 count="${'$'}expected" 2>/dev/null
                """.trimIndent() + "\n",
            )
            shell(paths.start(assetSize = 4), paths)
            eventually { Files.exists(paths.status) }

            assertEquals("DONE", Files.readString(paths.status))
            assertEquals(4L, Files.size(paths.download))
            assertFalse(Files.exists(paths.partial))
        }
    }

    @Test
    fun mismatchedDownloadedSizeMarksFailedAndCleansFiles() {
        withDownload { paths ->
            paths.installFakeAppProcess(
                """
                #!/bin/sh
                root="${'$'}5"
                nonce="${'$'}6"
                dd if=/dev/zero of="${'$'}root/.download-${'$'}nonce.zip" bs=1 count=2 2>/dev/null
                """.trimIndent() + "\n",
            )
            shell(paths.start(assetSize = 4), paths)
            eventually { Files.exists(paths.status) }

            assertEquals("FAILED", Files.readString(paths.status))
            assertFalse(Files.exists(paths.download))
            assertFalse(Files.exists(paths.partial))
        }
    }

    @Test
    fun failedHelperMarksFailedAndCleansFiles() {
        withDownload { paths ->
            paths.installFakeAppProcess("#!/bin/sh\nexit 1\n")
            shell(paths.start(assetSize = 4), paths)
            eventually { Files.exists(paths.status) }

            assertEquals("FAILED", Files.readString(paths.status))
            assertFalse(Files.exists(paths.download))
            assertFalse(Files.exists(paths.partial))
        }
    }

    private fun withDownload(block: (DownloadPaths) -> Unit) {
        val root = Files.createTempDirectory("driver-download-shell-")
        val paths = DownloadPaths(root)
        Files.createDirectory(paths.bin)
        paths.installFakeAppProcess("#!/bin/sh\nexec sleep 30\n")
        try {
            block(paths)
        } finally {
            shell(paths.cancel("0"), paths)
            root.toFile().deleteRecursively()
        }
    }

    private fun shell(command: String, paths: DownloadPaths): String {
        val rewritten = command.replace(
            "/system/bin/app_process",
            paths.appProcess.toString(),
        )
        val builder = ProcessBuilder("sh", "-c", rewritten).redirectErrorStream(true)
        builder.environment()["PATH"] = "${paths.bin}:${builder.environment()["PATH"]}"
        val process = builder.start()
        val output = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readText() } }
        try {
            assertTrue(process.waitFor(3, TimeUnit.SECONDS), "Shell did not return promptly")
            val result = output.get(3, TimeUnit.SECONDS)
            assertTrue(process.exitValue() == 0, result)
            return result
        } finally {
            process.destroyForcibly()
        }
    }

    private fun alive(pid: String): Boolean {
        if (!pid.matches(Regex("[0-9]+"))) return false
        return ProcessBuilder("sh", "-c", "kill -0 $pid 2>/dev/null").start().waitFor() == 0
    }

    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(condition())
    }

    private class DownloadPaths(val root: Path) {
        val bin: Path = root.resolve("bin")
        val appProcess: Path = bin.resolve("app_process")
        val download: Path = root.resolve(".download-a1.zip")
        val partial: Path = root.resolve(".download-a1.zip.part")
        val pid: Path = root.resolve(".download-a1.pid")
        val status: Path = root.resolve(".download-a1.status")

        fun installFakeAppProcess(script: String) {
            Files.writeString(appProcess, script)
            assertTrue(appProcess.toFile().setExecutable(true))
        }

        fun start(assetSize: Long = 1L): String = DriverRepository.startDownloadCommand(
            DriverReleaseAsset(
                "owner/repo",
                "driver.zip",
                "https://github.com/owner/repo/releases/download/v1/driver.zip",
                assetSize,
                0,
            ),
            root.toString(),
            "a1",
            partial.toString(),
            download.toString(),
            pid.toString(),
            status.toString(),
        )

        fun cancel(runner: String): String = DriverRepository.cancelDownloadCommand(
            partial.toString(),
            download.toString(),
            pid.toString(),
            status.toString(),
            runner,
            true,
        )
    }
}
