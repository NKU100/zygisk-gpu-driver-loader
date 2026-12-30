package io.github.nku100.webui.platform

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking

class ReleaseRequestTest {
    private class SlowResponse(private val status: Int = 200) : HttpURLConnection(URL("https://example.org")) {
        val reading = CountDownLatch(1)
        val closed = CountDownLatch(1)
        var chunks = 0

        override fun connect() {}
        override fun disconnect() = closed.countDown()
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = if (name == "Retry-After") "30" else null
        override fun getInputStream(): InputStream = object : InputStream() {
            override fun read(): Int = error("Expected a buffered read")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                reading.countDown()
                if (chunks == 80 || closed.await(15, TimeUnit.MILLISECONDS)) return -1
                bytes[offset] = 'a'.code.toByte()
                chunks++
                return 1
            }
        }
    }

    @Test
    fun individualReadsWithinTheTimeoutDoNotExtendTheOverallDeadline() = runBlocking {
        val slow = SlowResponse()
        val result = PlatformBridge.releaseResponse(slow, maxBytes = 1024, timeoutMillis = 150)
        assertEquals(0, result.statusCode)
        assertNotNull(result.error)
        assertEquals(0L, slow.closed.count)
        assertTrue(slow.chunks < 80)
    }

    @Test
    fun anErrorWithoutABodyKeepsItsRateLimitHeadersAndClosesTheConnection() = runBlocking {
        val response = SlowResponse(429)
        val result = PlatformBridge.releaseResponse(response, 1024, 45_000)
        assertEquals(429, result.statusCode)
        assertEquals(30L, result.retryAfter)
        assertEquals(0L, response.closed.count)
    }

    @Test
    fun leavingThePageClosesAnOngoingRead() = runBlocking {
        val slow = SlowResponse()
        val request = async(Dispatchers.IO) { PlatformBridge.releaseResponse(slow, 1024, 45_000) }
        assertTrue(slow.reading.await(3, TimeUnit.SECONDS))
        request.cancelAndJoin()
        assertEquals(0L, slow.closed.count)
        assertTrue(slow.chunks < 80)
    }
}
