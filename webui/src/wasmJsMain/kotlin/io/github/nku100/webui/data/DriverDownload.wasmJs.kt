package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.platform.PlatformBridge
import io.github.nku100.webui.platform.requireKsuBridge
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.js.Promise

private val root = "/data/adb/${ModuleInfo.MODULE_ID}/drivers"
private val worker = "sh " + quoteDriverArgument(ModuleInfo.MODULE_PROP_PATH.substringBeforeLast('/') + "/download-driver.sh")

// ksu.exec waits for the command on the WebView bridge. Only READY and exit cross this async bridge.
@JsFun("""
(bridge, command, key, ticket) => {
    let resolve;
    const completion = new Promise(done => { resolve = done; });
    const name = '__driver_fetch_' + key;
    const abandon = () => { if (ticket) bridge.io.File(ticket).delete(); };
    const finish = () => {
        window.removeEventListener('pagehide', abandon);
        delete window[name];
    };
    window[name] = {
        stdout: { emit(event, line) { if (event === 'data' && line === 'READY') resolve(true); } },
        stderr: { emit() {} },
        emit(event, code) {
            if (event === 'exit' || event === 'error') {
                resolve(false);
                // KernelSU emits both exit and error for a failed shell command.
                if (event === 'error' || code === 0) finish();
            }
        }
    };
    window.addEventListener('pagehide', abandon);
    try { bridge.ksu.spawn(command, '', '{}', name); }
    catch (error) { finish(); throw error; }
    return completion;
}
""")
private external fun spawnJs(bridge: JsAny, command: String, key: String, ticket: String): Promise<JsBoolean>

internal actual suspend fun withDriverDownload(
    asset: DriverReleaseAsset,
    key: String,
    consume: suspend (String) -> DriverImportResult,
): DriverImportResult {
    require(key.matches(Regex("[0-9a-f]{32}")))
    val ticket = "$root/.transfer-$key"
    val live = "$ticket/live"
    val start = "(umask 077; mkdir -p '$root' && test ! -L '$root' && mkdir '$ticket' && : > '$live')"
    check(withContext(NonCancellable) { PlatformBridge.exec(start).errno == 0 })
    var started = false
    try {
        currentCoroutineContext().ensureActive()
        val command = "$worker fetch $key ${asset.sizeBytes} ${quoteDriverArgument(asset.downloadUrl)}"
        val ready = withTimeoutOrNull(330_000L) {
            val result = spawnJs(requireKsuBridge(), command, key, live)
            started = true
            result.await<JsBoolean>().toBoolean()
        }
        check(ready == true)
        return consume("$ticket/driver.zip")
    } finally {
        // Let the worker cancel/clean its own provider row even if this coroutine is cancelled.
        withContext(NonCancellable) {
            try {
                PlatformBridge.deleteFile(live)
                if (!started) PlatformBridge.deleteFile(ticket)
            } catch (_: Exception) {
                // The worker may already have removed the marker before reporting its exit.
            }
        }
    }
}

internal actual suspend fun recoverDriverDownloads() {
    try {
        if (PlatformBridge.listDirectory(root).any { it.startsWith(".transfer-") }) {
            withTimeoutOrNull(75_000L) {
                spawnJs(requireKsuBridge(), "$worker recover", "recover", "").await<JsBoolean>()
            }
        }
    } catch (_: Exception) {
        // A missing directory on first launch or a failed recovery must not block local imports.
        currentCoroutineContext().ensureActive()
    }
}
