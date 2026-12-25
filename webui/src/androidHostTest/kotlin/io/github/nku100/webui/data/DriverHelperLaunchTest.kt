package io.github.nku100.webui.data

import io.github.nku100.webui.platform.ShellResult
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriverHelperLaunchTest {
    @Test
    fun listUsesFirstAvailableDalvikvm64() {
        withLaunchers { launchers ->
            launchers.install(launchers.artDalvik, "printf 'DALVIK_ART %s\\n' \"\$*\"")
            launchers.install(launchers.systemDalvik, "printf 'DALVIK_SYSTEM %s\\n' \"\$*\"")
            launchers.install(
                launchers.appProcess,
                "printf 'APP_PROCESS %s %s\\n' \"\${CLASSPATH:-}\" \"\$*\"",
            )

            val output = launchers.runListCommand()

            assertTrue(output.contains("DALVIK_ART -cp "))
            assertTrue(output.contains("io.github.nku100.gpudriver.DriverHelper list /storage/emulated/0/Download"))
            assertFalse(output.contains("DALVIK_SYSTEM"))
            assertFalse(output.contains("APP_PROCESS"))
        }
    }

    @Test
    fun listFallsBackToAppProcessWithoutDalvikvm64() {
        withLaunchers { launchers ->
            launchers.install(
                launchers.appProcess,
                "printf 'APP_PROCESS %s %s\\n' \"\${CLASSPATH:-}\" \"\$*\"",
            )

            val output = launchers.runListCommand()

            assertTrue(output.contains("APP_PROCESS "))
            assertTrue(output.contains("/driver-helper.dex "))
            assertTrue(output.contains("/system/bin io.github.nku100.gpudriver.DriverHelper list /storage/emulated/0/Download"))
        }
    }

    @Test
    fun helperExecutionKeepsInteractiveShellAlive() {
        withLaunchers { launchers ->
            launchers.install(launchers.artDalvik, "printf 'DALVIK_ART %s\\n' \"\$*\"")
            val process = ProcessBuilder("sh").redirectErrorStream(true).start()
            try {
                process.outputStream.bufferedWriter().use { input ->
                    input.write(launchers.rewrittenListCommand())
                    input.newLine()
                    input.write("printf 'SHELL_ALIVE:%s\\n' \"\$?\"")
                    input.newLine()
                }
                val output = CompletableFuture.supplyAsync {
                    process.inputStream.bufferedReader().use { it.readText() }
                }.get(3, TimeUnit.SECONDS)

                assertTrue(process.waitFor(3, TimeUnit.SECONDS), "interactive shell did not finish")
                assertEquals(0, process.exitValue(), output)
                assertTrue(output.contains("DALVIK_ART -cp "), output)
                assertTrue(output.contains("SHELL_ALIVE:0"), output)
            } finally {
                process.destroyForcibly()
            }
        }
    }

    private fun withLaunchers(block: (Launchers) -> Unit) {
        val root = Files.createTempDirectory("driver-helper-launch-")
        try {
            block(Launchers(root))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private class Launchers(val root: Path) {
        val artDalvik: Path = root.resolve("art/dalvikvm64")
        val runtimeDalvik: Path = root.resolve("runtime/dalvikvm64")
        val systemDalvik: Path = root.resolve("system/dalvikvm64")
        val appProcess: Path = root.resolve("system/app_process")

        fun install(path: Path, body: String) {
            Files.createDirectories(path.parent)
            Files.writeString(path, "#!/bin/sh\n$body\n")
            assertTrue(path.toFile().setExecutable(true))
        }

        fun runListCommand(): String = runShell(rewrite(captureListCommand()))

        fun rewrittenListCommand(): String = rewrite(captureListCommand())

        private fun captureListCommand(): String = runBlocking {
            var command = ""
            DriverRepository.listZipDirectory("/storage/emulated/0/Download") {
                command = it
                ShellResult(0, "DRIVER_IMPORT_V1\tOK\tLIST\n", "")
            }
            command
        }

        private fun rewrite(command: String): String = command
            .replace("'/apex/com.android.art/bin/dalvikvm64'", "'$artDalvik'")
            .replace("'/apex/com.android.runtime/bin/dalvikvm64'", "'$runtimeDalvik'")
            .replace("'/system/bin/dalvikvm64'", "'$systemDalvik'")
            .replace("'/system/bin/app_process'", "'$appProcess'")

        private fun runShell(command: String): String {
            val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertTrue(process.waitFor(3, TimeUnit.SECONDS), "shell command did not finish")
            assertEquals(0, process.exitValue(), output)
            return output
        }
    }
}
