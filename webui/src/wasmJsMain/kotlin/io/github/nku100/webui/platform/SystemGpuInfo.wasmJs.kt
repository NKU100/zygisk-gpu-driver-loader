package io.github.nku100.webui.platform

import kotlinx.coroutines.await
import kotlin.io.encoding.Base64
import kotlin.js.Promise

// spawn delivers a JavaScript call per line. Base64 keeps vkjson in one callback and
// protects percent escapes on hosts that deliver callbacks through javascript: URLs.
@JsFun("""
(bridge, command, key) => new Promise((resolve, reject) => {
    let output = '';
    window[key] = {
        stdout: { emit(event, line) { if (event === 'data') output += line; } },
        stderr: { emit() {} },
        emit(event, code) {
            if (event === 'exit' && code === 0) resolve(output);
            if (event === 'error') reject(new Error('GPU query failed'));
        }
    };
    bridge.ksu.spawn(command, '', '{}', key);
})
""")
private external fun spawnQuery(bridge: JsAny, command: String, key: String): Promise<JsString>

@JsFun("key => { delete window[key]; }")
private external fun removeCallback(key: String)

private var queryNumber = 0

internal actual suspend fun readSystemGpuInfo(): SystemGpuInfo = querySystemGpuInfo { command ->
    val key = "__gpu_info_${++queryNumber}"
    try {
        val pipe = "($command) | /system/bin/base64 -w 0; echo"
        val output = spawnQuery(requireKsuBridge(), pipe, key).await<JsString>().toString()
        Base64.decode(output).takeIf { it.size <= MAX_GPU_BYTES }?.decodeToString(throwOnInvalidSequence = true)
    } finally {
        removeCallback(key)
    }
}
