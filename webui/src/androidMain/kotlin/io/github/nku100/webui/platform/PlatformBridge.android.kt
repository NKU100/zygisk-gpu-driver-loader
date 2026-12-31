package io.github.nku100.webui.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

actual val isAndroidPlatform: Boolean = true

actual val platformKind: PlatformKind = PlatformKind.ANDROID

actual fun preparePlatformHost(): HostSupport = HostSupport.Supported

actual fun openUrl(url: String) {
    val context = PlatformBridge.appContext ?: return
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

actual object PlatformBridge {
    private const val ERROR_BODY_LIMIT_BYTES = 4096L

    // Set by the Activity on creation
    var appContext: Context? = null
    var toastCallback: ((String) -> Unit)? = null

    actual suspend fun listDrivers(): List<DriverInfo> = DriverRepository.listStored()

    actual suspend fun deleteDriver(driverId: String): DriverDeleteResult = DriverRepository.deleteStored(driverId)

    /** Escape a value for safe use as a shell argument (wraps in single quotes). */
    private fun shellEscape(arg: String): String =
        "'${arg.replace("'", "'\\''")}'"

    actual suspend fun exec(command: String): ShellResult = executeRootCommand(command, 60)

    actual suspend fun fetchReleaseMetadata(
        url: String,
        maxBytes: Long,
        timeoutMillis: Long,
    ): HttpTextResponse = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://", ignoreCase = true)) {
            return@withContext HttpTextResponse(0, "", "Only HTTPS URLs are supported")
        }
        val connection = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMillis.coerceIn(1L, 15_000L).toInt()
                readTimeout = timeoutMillis.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "GPU-Driver-Loader")
            }
        } catch (error: Exception) {
            return@withContext HttpTextResponse(0, "", error.message ?: "Invalid URL")
        }
        releaseResponse(connection, maxBytes, timeoutMillis)
    }

    internal suspend fun releaseResponse(
        connection: HttpURLConnection,
        maxBytes: Long,
        timeoutMillis: Long,
    ): HttpTextResponse = withContext(Dispatchers.IO) {
        // A socket read timeout starts over with each chunk. Disconnect while the
        // blocking read is in flight when the overall deadline or the caller cancels.
        try {
            withTimeoutOrNull(timeoutMillis) {
                val reader = async { readReleaseResponse(connection, maxBytes) }
                try {
                    reader.await()
                } finally {
                    connection.disconnect()
                }
            } ?: HttpTextResponse(0, "", "Request timed out")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            HttpTextResponse(0, "", error.message ?: "Request failed")
        }
    }

    private suspend fun readReleaseResponse(connection: HttpURLConnection, maxBytes: Long): HttpTextResponse {
        val status = connection.responseCode
        val response = HttpTextResponse(
            statusCode = status,
            text = "",
            link = connection.getHeaderField("Link"),
            remaining = connection.getHeaderField("X-RateLimit-Remaining")?.toIntOrNull(),
            resetSeconds = connection.getHeaderField("X-RateLimit-Reset")?.toLongOrNull(),
            retryAfter = connection.getHeaderField("Retry-After")?.toLongOrNull(),
        )
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val limit = if (status in 200..299) maxBytes else ERROR_BODY_LIMIT_BYTES
        if (stream == null) {
            return response.copy(
                error = if (status in 200..299) "Response body unavailable" else null,
            )
        }
        val body = stream.use { readBounded(it, limit) }
            ?: return response.copy(error = "Response exceeds size limit")
        return response.copy(text = body.decodeToString())
    }

    actual suspend fun execDriverImport(command: String): ShellResult = executeRootCommand(command, 5 * 60)

    actual fun currentTimeMillis(): Long = System.currentTimeMillis()

    internal suspend fun executeRootCommand(
        command: String,
        timeoutSeconds: Long,
        input: String? = null,
    ): ShellResult = withContext(Dispatchers.IO) {
        try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", command))
            try {
                coroutineScope {
                    val stdout = async(Dispatchers.IO) { process.inputStream.bufferedReader().use { it.readText() } }
                    val stderr = async(Dispatchers.IO) { process.errorStream.bufferedReader().use { it.readText() } }
                    val stdin = input?.let { text ->
                        async(Dispatchers.IO) {
                            process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
                        }
                    }
                    if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                        process.destroyForcibly()
                        ShellResult(-1, stdout.await(), "Root command timed out: ${stderr.await()}")
                    } else {
                        stdin?.await()
                        ShellResult(process.exitValue(), stdout.await(), stderr.await())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ShellResult(-1, "", e.message ?: "Unknown error")
            } finally {
                process.destroy()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ShellResult(-1, "", e.message ?: "Failed to execute su")
        }
    }

    private suspend fun readBounded(input: InputStream, maxBytes: Long): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) return output.toByteArray()
            total += read
            if (total > maxBytes) return null
            output.write(buffer, 0, read)
        }
    }

    actual fun toast(message: String) {
        toastCallback?.invoke(message)
    }

    actual suspend fun listPackages(): List<PackageInfo> = withContext(Dispatchers.IO) {
        val packages = RootAccess.packages(userId = android.os.Process.myUid() / 100000)
        val pm = appContext?.packageManager ?: return@withContext packages
        packages.map { pkg ->
            try {
                val info = pm.getApplicationInfo(pkg.packageName, 0)
                pkg.copy(label = info.loadLabel(pm).toString(), iconModel = info)
            } catch (_: Exception) {
                pkg
            }
        }.sortedBy { it.label.lowercase() }
    }

    actual suspend fun readFile(path: String): String = withContext(Dispatchers.IO) {
        val result = exec("cat ${shellEscape(path)}")
        if (result.errno != 0) {
            throw IllegalStateException(
                "Failed to read $path: ${result.stderr.ifBlank { "errno=${result.errno}" }}"
            )
        }
        result.stdout
    }

    actual suspend fun readFileTail(path: String, maxLines: Int): String =
        tailLinesText(readFile(path), maxLines)

    actual suspend fun fileExists(path: String): Boolean {
        // su can return 1 before running the shell, just like a negative test -e.
        val result = exec("if test -e ${shellEscape(path)}; then echo exists; else echo missing; fi")
        return RootAccess.parseFileExists(result)
    }

    actual suspend fun listDirectory(path: String): List<String> = withContext(Dispatchers.IO) {
        val result = exec("ls -1 ${shellEscape(path)}")
        if (result.errno != 0) {
            if (!fileExists(path)) return@withContext emptyList()
            throw IllegalStateException(
                "Failed to list $path: ${result.stderr.ifBlank { "errno=${result.errno}" }}"
            )
        }
        result.stdout.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    }

    actual suspend fun writeFile(path: String, content: String) {
        // A large profile list exceeds the single-argument limit of su -c.
        val result = executeRootCommand("umask 077; cat > ${shellEscape(path)}", 60, content)
        check(result.errno == 0) {
            "Failed to write $path: ${result.stderr.ifBlank { "errno=${result.errno}" }}"
        }
    }

    actual suspend fun clearFile(path: String) {
        writeFile(path, "")
    }

    actual suspend fun deleteFile(path: String) {
        withContext(Dispatchers.IO) {
            val result = exec("rm -f ${shellEscape(path)}")
            if (result.errno != 0) {
                throw IllegalStateException(
                    "Failed to delete $path: ${result.stderr.ifBlank { "errno=${result.errno}" }}"
                )
            }
        }
    }
}
