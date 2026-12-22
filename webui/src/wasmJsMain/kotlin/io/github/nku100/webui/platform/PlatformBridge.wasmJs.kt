package io.github.nku100.webui.platform

import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverRepository
import kotlinx.coroutines.await
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlin.js.Promise

@JsFun("""
(command, options) => {
    return new Promise((resolve, reject) => {
        const callbackName = '__ksu_exec_' + Date.now() + '_' + Math.random().toString(36).slice(2);
        window[callbackName] = (errno, stdout, stderr) => {
            delete window[callbackName];
            resolve({ errno: errno, stdout: stdout, stderr: stderr });
        };
        try {
            ksu.exec(command, JSON.stringify(options), callbackName);
        } catch (e) {
            delete window[callbackName];
            reject(e);
        }
    });
}
""")
private external fun ksuExecJs(command: String, options: JsAny): Promise<JsAny>

@JsFun("""
(url, maxBytes, timeoutMillis) => {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMillis);
    return fetch(url, {
        method: 'GET',
        headers: { 'Accept': 'application/vnd.github+json' },
        signal: controller.signal,
        redirect: 'follow'
    }).then(async (response) => {
        if (!response.ok) {
            let detail = '';
            try { detail = (await response.text()).slice(0, 4096); } catch (_) {}
            return { statusCode: response.status, text: detail, error: '' };
        }
        if (!response.body || typeof response.body.getReader !== 'function') {
            const buffer = await response.arrayBuffer();
            if (buffer.byteLength > maxBytes) {
                return { statusCode: response.status, text: '', error: 'Response exceeds size limit' };
            }
            return { statusCode: response.status, text: new TextDecoder('utf-8').decode(buffer), error: '' };
        }
        const reader = response.body.getReader();
        const chunks = [];
        let total = 0;
        while (true) {
            const { done, value } = await reader.read();
            if (done) break;
            total += value.byteLength;
            if (total > maxBytes) {
                try { await reader.cancel(); } catch (_) {}
                return { statusCode: response.status, text: '', error: 'Response exceeds size limit' };
            }
            chunks.push(value);
        }
        const bytes = new Uint8Array(total);
        let offset = 0;
        for (const chunk of chunks) {
            bytes.set(chunk, offset);
            offset += chunk.byteLength;
        }
        return { statusCode: response.status, text: new TextDecoder('utf-8').decode(bytes), error: '' };
    }).catch((error) => {
        const message = error && error.name === 'AbortError'
            ? 'Request timed out'
            : String((error && error.message) || error);
        return { statusCode: 0, text: '', error: message };
    }).finally(() => {
        clearTimeout(timer);
    });
}
""")
private external fun fetchReleaseMetadataJs(url: String, maxBytes: Int, timeoutMillis: Int): Promise<JsAny>

@JsFun("(response) => response.statusCode")
private external fun getHttpStatusCode(response: JsAny): Int

@JsFun("(response) => response.text")
private external fun getHttpText(response: JsAny): String

@JsFun("(response) => response.error")
private external fun getHttpError(response: JsAny): String

// Empty JS object for default exec options
@JsFun("() => ({})")
private external fun emptyJsObject(): JsAny

@JsFun("(msg) => ksu.toast(msg)")
private external fun ksuToastJs(message: String)

@JsFun("(v) => ksu.enableEdgeToEdge(v)")
private external fun ksuEnableEdgeToEdgeJs(enable: Boolean)

@JsFun("""
() => {
    const ksu = typeof window !== 'undefined' ? window.ksu : undefined;
    if (!ksu) {
        return JSON.stringify({
            hasExec: false,
            hasToast: false,
            hasEnableEdgeToEdge: false,
            pmVersion: 0,
            ioVersion: 0
        });
    }
    let pmVersion = 0;
    let ioVersion = 0;
    try {
        if (typeof ksu.pm === 'function') pmVersion = Number(ksu.pm().version()) || 0;
    } catch (_) {}
    try {
        if (typeof ksu.io === 'function') ioVersion = Number(ksu.io().version()) || 0;
    } catch (_) {}
    return JSON.stringify({
        hasExec: typeof ksu.exec === 'function',
        hasToast: typeof ksu.toast === 'function',
        hasEnableEdgeToEdge: typeof ksu.enableEdgeToEdge === 'function',
        pmVersion: pmVersion,
        ioVersion: ioVersion
    });
}
""")
private external fun readHostCapabilitySnapshotJs(): String

@JsFun("(type) => ksu.pm().listPackages(type)")
private external fun ksuPmListPackagesJs(type: String): String

@JsFun("(namesJson) => ksu.pm().getPackagesInfo(namesJson)")
private external fun ksuPmGetPackagesInfoJs(namesJson: String): String

@JsFun("(path) => ksu.io().File(path).exists()")
private external fun ksuFileExistsJs(path: String): Boolean

@JsFun("(path) => ksu.io().FileInputStream().open(path)")
private external fun ksuInputStreamOpenJs(path: String): String

@JsFun("(id, maxBytes) => ksu.io().FileInputStream().read(id, maxBytes)")
private external fun ksuInputStreamReadJs(id: String, maxBytes: Int): String

@JsFun("(id) => ksu.io().FileInputStream().close(id)")
private external fun ksuInputStreamCloseJs(id: String): Boolean

@JsFun("(path, append) => ksu.io().FileOutputStream().open(path, append)")
private external fun ksuOutputStreamOpenJs(path: String, append: Boolean): String

@JsFun("(id, data) => ksu.io().FileOutputStream().write(id, data)")
private external fun ksuOutputStreamWriteJs(id: String, data: String): Boolean

@JsFun("(id) => ksu.io().FileOutputStream().flush(id)")
private external fun ksuOutputStreamFlushJs(id: String): Boolean

@JsFun("(id) => ksu.io().FileOutputStream().close(id)")
private external fun ksuOutputStreamCloseJs(id: String): Boolean

@JsFun("(result) => result.errno")
private external fun getErrno(result: JsAny): Int

@JsFun("(result) => result.stdout")
private external fun getStdout(result: JsAny): String

@JsFun("(result) => result.stderr")
private external fun getStderr(result: JsAny): String

@JsFun("() => Date.now()")
private external fun currentTimeMillisJs(): Double

@JsFun("""(url) => {
    window.ksu.toast('Redirecting to ' + url);
    setTimeout(function() {
        var cb = '__open_url_' + Date.now() + '_' + Math.random().toString(36).slice(2);
        window[cb] = function(errno, stdout, stderr) {
            delete window[cb];
            if (errno !== 0) {
                window.ksu.toast('Failed to open URL: ' + (stderr || ('errno=' + errno)));
            }
        };
        try {
            var escaped = url.replace(/'/g, "'\\\\''");
            window.ksu.exec("am start -a android.intent.action.VIEW -d '" + escaped + "'", '{}', cb);
        } catch (e) {
            delete window[cb];
            window.ksu.toast('Failed to open URL: ' + e);
        }
    }, 100);
}""")
private external fun openUrlJs(url: String)

private object WebViewFileInput : RawFileInput {
    override fun open(path: String): String = ksuInputStreamOpenJs(path)
    override fun read(id: String, maxBytes: Int): String = ksuInputStreamReadJs(id, maxBytes)
    override fun close(id: String): Boolean = ksuInputStreamCloseJs(id)
}

private object WebViewFileOutput : RawFileOutput {
    override fun open(path: String, append: Boolean): String = ksuOutputStreamOpenJs(path, append)
    override fun write(id: String, base64: String): Boolean = ksuOutputStreamWriteJs(id, base64)
    override fun flush(id: String): Boolean = ksuOutputStreamFlushJs(id)
    override fun close(id: String): Boolean = ksuOutputStreamCloseJs(id)
}

actual val isAndroidPlatform: Boolean = false

actual val platformKind: PlatformKind = PlatformKind.KERNELSU_WEBVIEW

actual fun preparePlatformHost(): HostSupport {
    val snapshot = try {
        parseHostCapabilitySnapshot(readHostCapabilitySnapshotJs())
    } catch (_: Exception) {
        return HostSupport.Unsupported
    }
    val support = evaluateHostSupport(snapshot)
    if (support == HostSupport.Supported) {
        try {
            ksuEnableEdgeToEdgeJs(true)
        } catch (_: Throwable) {
            return HostSupport.Unsupported
        }
    }
    return support
}

actual fun openUrl(url: String) = openUrlJs(url)

actual object PlatformBridge {
    actual suspend fun fetchReleaseMetadata(
        url: String,
        maxBytes: Long,
        timeoutMillis: Long,
    ): HttpTextResponse {
        if (!url.startsWith("https://", ignoreCase = true)) {
            return HttpTextResponse(0, "", "Only HTTPS URLs are supported")
        }
        if (maxBytes !in 1..Int.MAX_VALUE.toLong() || timeoutMillis !in 1..Int.MAX_VALUE.toLong()) {
            return HttpTextResponse(0, "", "Invalid request limits")
        }
        val result = fetchReleaseMetadataJs(url, maxBytes.toInt(), timeoutMillis.toInt()).await<JsAny>()
        return HttpTextResponse(
            statusCode = getHttpStatusCode(result),
            text = getHttpText(result),
            error = getHttpError(result).takeIf { it.isNotEmpty() },
        )
    }

    actual suspend fun execDriverImport(command: String): ShellResult = exec(command)

    actual fun currentTimeMillis(): Long = currentTimeMillisJs().toLong()

    actual suspend fun listDrivers(): List<DriverInfo> = DriverRepository.listStored()

    actual suspend fun deleteDriver(driverId: String): DriverDeleteResult = DriverRepository.deleteStored(driverId)

    actual suspend fun exec(command: String): ShellResult {
        val result = ksuExecJs(command, emptyJsObject()).await<JsAny>()
        return ShellResult(
            errno = getErrno(result),
            stdout = getStdout(result),
            stderr = getStderr(result),
        )
    }

    actual fun toast(message: String) {
        ksuToastJs(message)
    }

    actual suspend fun listPackages(): List<PackageInfo> {
        val names = parseKsuPackageNames(ksuPmListPackagesJs("all"))
        check(names.isNotEmpty()) { "KernelSU package inventory is empty" }
        val rawMetadata = ksuPmGetPackagesInfoJs(Json.encodeToString(names))
        return normalizeKsuPackageMetadata(names, rawMetadata)
    }

    actual suspend fun readFile(path: String): String =
        readBytesChunked(WebViewFileInput, path) { yield() }.decodeToString()

    actual suspend fun fileExists(path: String): Boolean = ksuFileExistsJs(path)

    actual suspend fun writeFile(path: String, content: String) {
        writeBytesChunked(WebViewFileOutput, path, content.encodeToByteArray()) { yield() }
    }
}
