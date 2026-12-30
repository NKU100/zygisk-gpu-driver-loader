package io.github.nku100.webui.platform

import kotlinx.coroutines.await
import kotlin.js.Promise
import kotlin.time.TimeSource

// A coroutine yield can resume in the same microtask queue and starve WebView rendering.
@JsFun("""() => globalThis.scheduler?.yield ? globalThis.scheduler.yield() : new Promise(done => setTimeout(done, 0))""")
private external fun yieldToBrowserJs(): Promise<JsAny?>

internal class WebViewIoScheduler {
    private var lastYield = TimeSource.Monotonic.markNow()

    suspend fun yieldIfNeeded() {
        if (lastYield.elapsedNow().inWholeMilliseconds >= 8) {
            yieldToBrowserJs().await<JsAny?>()
            lastYield = TimeSource.Monotonic.markNow()
        }
    }
}
