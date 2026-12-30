package io.github.nku100.webui.app

import io.github.nku100.webui.data.CacheSnapshot
import io.github.nku100.webui.data.GitHubApi
import io.github.nku100.webui.data.ReleaseHistory
import io.github.nku100.webui.data.ReleasePage
import io.github.nku100.webui.data.ReleaseSlice
import io.github.nku100.webui.data.ReleaseStorage
import io.github.nku100.webui.data.RepositoryMetadata
import io.github.nku100.webui.platform.HttpTextResponse
import io.github.nku100.webui.ui.screen.drivers.shouldLoadNext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseCatalogTest {
    private val repo = "test/drivers"
    private var now = 100_000_000L
    private val stars = HttpTextResponse(200, """{"stargazers_count":99,"description":"  Adreno drivers  "}""")

    internal class Store : ReleaseStorage {
        val removed = mutableListOf<String>()
        var snapshot = CacheSnapshot(revision = "original", metadataRevision = "initial")
        val pages = mutableMapOf<String, ReleasePage>()
        var reject = false
        var reads = 0
        var afterRead: () -> Unit = {}
        var afterPublish: () -> Unit = {}
        override suspend fun open(repo: String) = snapshot

        override suspend fun read(repo: String, part: ReleaseSlice): ReleasePage {
            reads++
            return pages.getValue(part.key).also { afterRead() }
        }

        override suspend fun publish(
            repo: String, old: CacheSnapshot, history: ReleaseHistory, part: ReleaseSlice, page: ReleasePage,
        ) {
            check(!reject)
            snapshot = snapshot.copy(history = history, revision = part.key)
            pages[part.key] = page
            afterPublish()
        }

        override suspend fun publishMetadata(repo: String, old: CacheSnapshot, metadata: RepositoryMetadata): String {
            check(!reject)
            snapshot = snapshot.copy(metadata = metadata, metadataRevision = "star")
            return "star"
        }

        override suspend fun remove(repo: String) {
            removed += repo
            pages.clear()
            snapshot = CacheSnapshot(revision = "new", metadataRevision = "initial")
        }
    }

    private fun page(id: Int, next: Int? = null, asset: Boolean = true): HttpTextResponse {
        val files = if (asset) """{"name":"d.zip","size":4,"browser_download_url":"https://github.com/$repo/releases/download/test/d.zip"}""" else ""
        val body = """[{"id":$id,"tag_name":"v$id","assets":[$files]}]"""
        return HttpTextResponse(200, body, link = next?.let {
            """<https://api.github.com/repos/$repo/releases?page=$it>; rel="next""""
        })
    }

    @Test
    fun oldStarOnlyCacheIsRefreshedOnceAndKeepsTheLastKnownCountWhenOffline() = runTest {
        val storage = Store()
        storage.snapshot = storage.snapshot.copy(metadata = RepositoryMetadata(42, now))
        var calls = 0
        val client = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            if ("releases?" in url) page(1)
            else if (++calls == 1) HttpTextResponse(502, "")
            else HttpTextResponse(200, """{"stargazers_count":0,"description":null}""")
        }) { now }
        client.visible(listOf(repo)).joinAll()
        assertEquals(42, client.states.value.getValue(repo).stars)
        client.leave()
        client.visible(listOf(repo)).joinAll()
        assertEquals(0, client.states.value.getValue(repo).stars)
        client.leave()
        client.visible(listOf(repo)).joinAll()
        assertEquals(2, calls)
    }

    @Test
    fun clearingTheDescriptionUpdatesBothClientsAndDoesNotTriggerRepeatedRequests() = runTest {
        val storage = Store()
        var calls = 0
        val api = GitHubApi { url, _, _ ->
            if ("releases?" in url) page(1)
            else if (++calls == 1) stars
            else HttpTextResponse(200, """{"stargazers_count":101,"description":null}""")
        }
        suspend fun open(): ReleaseState {
            val client = ReleaseCatalog(this, storage, api) { now }
            client.visible(listOf(repo)).joinAll()
            return client.states.value.getValue(repo)
        }
        assertEquals("Adreno drivers", open().description)
        now += 24 * 3_600_000L - 1
        assertEquals("Adreno drivers", open().description)
        assertEquals(1, calls)
        now++
        assertEquals("", open().description)
        assertEquals(101, open().stars)
        assertEquals(2, calls)
    }

    @Test
    fun openingDuringFirstFetchSharesRequestAndExpiresStarsSeparately() = runTest {
        val storage = Store()
        val start = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var metadata = 0
        var starCalls = 0
        val api = GitHubApi { url, _, _ ->
            if ("releases?" in url) {
                metadata++
                start.complete(Unit)
                gate.await()
                page(metadata)
            } else {
                starCalls++
                stars
            }
        }
        val client = ReleaseCatalog(this, storage, api) { now }
        val tasks = client.visible(listOf(repo, repo.uppercase()))
        start.await()
        val first = client.enter(repo)
        gate.complete(Unit)
        tasks.joinAll()
        first.join()
        assertEquals(1, metadata)
        assertEquals(1, starCalls)
        assertEquals("v1", client.states.value.getValue(repo).latest?.title)
        val other = ReleaseCatalog(this, storage, api) { now }
        other.visible(listOf(repo)).joinAll()
        assertEquals(0, storage.reads)
        other.enter(repo).join()
        assertEquals(1, storage.reads)
        assertEquals(1, metadata)
        assertEquals(99, other.states.value.getValue(repo).stars)
        assertEquals("Adreno drivers", other.states.value.getValue(repo).description)
        now += 3_600_000
        other.visible(listOf(repo)).joinAll()
        assertEquals(2, metadata)
        assertEquals(1, starCalls)
        other.leave()
        now += 23 * 3_600_000L
        other.visible(listOf(repo)).joinAll()
        assertEquals(2, starCalls)
    }

    @Test
    fun twoConcurrentCallsAtMostAndQueuedWorkHonorsServerCooldown() = runTest {
        var active = 0
        var peak = 0
        var calls = 0
        val names = listOf(repo, "test/two", "test/three", "test/four")
        val client = ReleaseCatalog(this, Store(), GitHubApi { _, _, _ ->
            calls++
            peak = maxOf(peak, ++active)
            yield()
            active--
            HttpTextResponse(403, "", remaining = 0, resetSeconds = now / 1000 + 60, retryAfter = 80)
        }) { now }
        client.visible(names).joinAll()
        assertEquals(2, calls)
        assertEquals(2, peak)
        assertEquals(now + 80_000, client.notice.value?.limit?.until)
        client.dismiss()
        client.enter(repo).join()
        client.refresh(repo).join()
        assertEquals(2, calls)
        now += 80_000
        client.refresh(repo).join()
        assertEquals(3, calls)
    }

    @Test
    fun retryAfterCooldownShowsTheNewLimitOnTheSamePage() = runTest {
        var failures = 0
        val client = ReleaseCatalog(this, Store(), GitHubApi { url, _, _ ->
            if ("&page=2" in url) {
                failures++
                HttpTextResponse(429, "rate limit", retryAfter = 30)
            } else page(1, 2)
        }) { now }
        client.enter(repo).join()
        client.more(repo).join()
        assertEquals(now + 30_000, client.notice.value?.limit?.until)
        client.dismiss()
        now += 31_000
        client.more(repo, manual = true).join()
        assertEquals(2, failures)
        val failure = assertNotNull(client.states.value.getValue(repo).appendFailure)
        assertEquals(now + 30_000, failure.limit?.until)
        assertEquals(failure, client.notice.value)
    }

    @Test
    fun earlyRetryIsQuietAndExplicitRefreshShowsRemainingTimeWithoutRequests() = runTest {
        var calls = 0
        val client = ReleaseCatalog(this, Store(), GitHubApi { _, _, _ ->
            if (++calls == 1) page(1, 2) else HttpTextResponse(429, "rate limit", retryAfter = 30)
        }) { now }
        client.enter(repo).join()
        client.more(repo).join()
        val first = assertNotNull(client.notice.value)
        client.dismiss()
        now += 29_999
        repeat(3) {
            client.more(repo, manual = true).join()
            assertNull(client.notice.value)
            assertEquals(first, client.states.value.getValue(repo).appendFailure)
        }
        client.refresh(repo).join()
        assertEquals(first, client.notice.value)
        assertEquals(2, calls)
    }

    @Test
    fun newLimitAfterASuccessfulRetryIsShownOnTheFollowingPage() = runTest {
        var calls = 0
        val client = ReleaseCatalog(this, Store(), GitHubApi { _, _, _ ->
            when (++calls) {
                1 -> page(1, 2)
                2 -> HttpTextResponse(403, "limit", remaining = 0, resetSeconds = now / 1000 + 24)
                3 -> page(2, 3)
                else -> HttpTextResponse(429, "secondary rate limit", retryAfter = 32)
            }
        }) { now }
        client.enter(repo).join()
        client.more(repo).join()
        assertTrue(assertNotNull(client.notice.value?.limit).quota)
        client.dismiss()
        now += 24_000
        client.more(repo, manual = true).join()
        assertNull(client.notice.value)
        client.more(repo).join()
        assertEquals(4, calls)
        assertEquals(listOf(1L, 2L), client.states.value.getValue(repo).items.map { it.id })
        assertEquals(now + 32_000, client.notice.value?.limit?.until)
        assertFalse(assertNotNull(client.notice.value?.limit).quota)
    }

    @Test
    fun unknownLimitOnRetryKeepsExponentialBackoffAndIsShownAgain() = runTest {
        var calls = 0
        val client = ReleaseCatalog(this, Store(), GitHubApi { _, _, _ ->
            if (++calls == 1) page(1, 2) else HttpTextResponse(429, "rate limit")
        }) { now }
        client.enter(repo).join()
        client.more(repo).join()
        assertEquals(now + 60_000, client.notice.value?.limit?.until)
        client.dismiss()
        now += 60_000
        client.more(repo, manual = true).join()
        assertEquals(3, calls)
        val next = assertNotNull(client.states.value.getValue(repo).appendFailure?.limit)
        assertEquals(now + 120_000, next.until)
        assertFalse(next.known)
        assertEquals(next, client.notice.value?.limit)
    }

    @Test
    fun overlappingLimitsDoNotReopenADismissedDialogWhileExtendingTheWait() = runTest {
        val releaseSecond = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        var calls = 0
        val client = ReleaseCatalog(this, Store(), GitHubApi { _, _, _ ->
            if (++calls == 1) {
                secondStarted.await()
                HttpTextResponse(403, "rate limit", remaining = 0, retryAfter = 30)
            } else {
                secondStarted.complete(Unit)
                releaseSecond.await()
                HttpTextResponse(429, "rate limit", retryAfter = 90)
            }
        }) { now }
        val jobs = client.visible(listOf(repo, "test/two"))
        jobs.first().join()
        assertEquals(now + 30_000, client.notice.value?.limit?.until)
        client.dismiss()
        releaseSecond.complete(Unit)
        jobs.joinAll()
        assertNull(client.notice.value)
        val extendedUntil = now + 90_000
        now += 31_000
        client.visible(listOf("test/three")).joinAll()
        assertEquals(2, calls)
        assertEquals(extendedUntil, client.states.value.getValue("test/three").failure?.limit?.until)
        assertNull(client.notice.value)
        now = extendedUntil
        client.visible(listOf("test/four")).joinAll()
        assertEquals(3, calls)
        assertEquals(now + 90_000, client.notice.value?.limit?.until)
    }

    @Test
    fun mixedConcurrentErrorsAreStillOneNoticePerBatch() = runTest {
        val releaseSecond = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        var calls = 0
        val client = ReleaseCatalog(this, Store(), GitHubApi { url, _, _ ->
            if ("releases?" !in url) stars
            else if (++calls == 1) {
                secondStarted.await()
                HttpTextResponse(503, "offline")
            } else {
                secondStarted.complete(Unit)
                releaseSecond.await()
                HttpTextResponse(429, "rate limit", retryAfter = 45)
            }
        }) { now }
        val jobs = client.visible(listOf(repo, "test/two"))
        jobs.first().join()
        assertNull(assertNotNull(client.notice.value).limit)
        client.dismiss()
        releaseSecond.complete(Unit)
        jobs.joinAll()
        assertEquals(now + 45_000, client.states.value.getValue("test/two").failure?.limit?.until)
        assertNull(client.notice.value)
    }

    @Test
    fun failedRefreshPreservesRowsAndLastValidationAndAppendCanRetry() = runTest {
        val storage = Store()
        var good = true
        val client = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            if (!good) HttpTextResponse(403, "private") else if ("&page=2" in url) page(2) else page(1, 2)
        }) { now }
        client.enter(repo).join()
        val old = storage.snapshot
        good = false
        now += 100
        client.refresh(repo).join()
        assertEquals(old, storage.snapshot)
        val failure = client.states.value.getValue(repo)
        assertEquals(listOf(1L), failure.items.map { it.id })
        assertEquals(0, failure.scrollToTop)
        assertNull(assertNotNull(client.notice.value).limit)
        client.dismiss()
        good = true
        client.refresh(repo).join()
        assertEquals(1, client.states.value.getValue(repo).scrollToTop)
        good = false
        client.more(repo).join()
        assertNotNull(client.states.value.getValue(repo).appendFailure)
        assertNull(client.notice.value)
        good = true
        client.more(repo, manual = true).join()
        assertEquals(listOf(1L, 2L), client.states.value.getValue(repo).items.map { it.id })
        assertNull(client.states.value.getValue(repo).nextAt)
    }

    @Test
    fun twoFilteredPagesPauseUntilUserRequestsMore() = runTest {
        var count = 0
        val client = ReleaseCatalog(this, Store(), GitHubApi { _, _, _ ->
            count++
            if (count < 3) page(count, count + 1, asset = false) else page(count)
        }) { now }
        client.enter(repo).join()
        assertEquals(0, client.states.value.getValue(repo).nextAt)
        client.more(repo).join()
        val empty = client.states.value.getValue(repo)
        assertTrue(empty.hasMore)
        assertNull(empty.nextAt)
        client.more(repo).join()
        assertEquals(2, count)
        client.more(repo, manual = true).join()
        assertEquals("v3", client.states.value.getValue(repo).latest?.title)
        assertFalse(client.states.value.getValue(repo).hasMore)
    }

    @Test
    fun filteredHistoryStopsEvenWhenTheOnlyCardStaysVisible() = runTest {
        val calls = mutableListOf<Int>()
        val client = ReleaseCatalog(this, Store(), GitHubApi { url, _, _ ->
            val n = url.substringAfter("&page=", "1").toInt()
            calls += n
            val from = 1 + (n - 1) * 50
            val body = (from..from + 49).joinToString(",", "[", "]") {
                page(it, asset = it == 1).text.drop(1).dropLast(1)
            }
            page(from, if (n == 10) null else n + 1).copy(text = body)
        }) { now }
        fun state() = client.states.value.getValue(repo)
        client.enter(repo).join()
        repeat(10) {
            if (shouldLoadNext(state().nextAt, 0)) client.more(repo).join()
        }
        assertEquals(listOf(1, 2, 3), calls)
        assertEquals(listOf(1L), state().items.map { it.id })
        assertTrue(state().hasMore)
        assertNull(state().nextAt)
        client.more(repo).join()
        assertEquals(3, calls.size)
        client.more(repo, manual = true).join()
        client.more(repo).join()
        assertEquals(listOf(1, 2, 3, 4), calls)
        assertTrue(state().hasMore)
        assertNull(state().nextAt)
    }

    @Test
    fun findingADownloadResumesPrefetchAndTheLastPageNeedsNoSwipe() = runTest {
        val calls = mutableListOf<Int>()
        val client = ReleaseCatalog(this, Store(), GitHubApi { url, _, _ ->
            val n = url.substringAfter("&page=", "1").toInt()
            calls += n
            page(n, if (n < 7) n + 1 else null, asset = n in listOf(1, 4, 6))
        }) { now }
        fun state() = client.states.value.getValue(repo)
        client.enter(repo).join()
        repeat(3) { client.more(repo).join() }
        assertEquals(listOf(1, 2, 3), calls)
        client.more(repo, manual = true).join()
        assertEquals(2, state().nextAt)
        repeat(4) { client.more(repo).join() }
        assertEquals((1..7).toList(), calls)
        assertEquals(listOf(1L, 4L, 6L), state().items.map { it.id })
        assertFalse(state().hasMore)
        assertNull(state().nextAt)
    }

    @Test
    fun reopeningACachedGapDoesNotSpendMoreRequestsOrHideCachedDownloads() = runTest {
        val storage = Store()
        val calls = mutableListOf<Int>()
        val api = GitHubApi { url, _, _ ->
            val n = url.substringAfter("&page=", "1").toInt()
            calls += n
            page(n, n + 1, asset = n == 1 || n == 4)
        }
        val first = ReleaseCatalog(this, storage, api) { now }
        first.enter(repo).join()
        repeat(2) { first.more(repo).join() }
        first.leave()
        val second = ReleaseCatalog(this, storage, api) { now }
        second.enter(repo).join()
        repeat(4) { second.more(repo).join() }
        assertEquals(listOf(1, 2, 3), calls)
        second.more(repo, manual = true).join()
        second.leave()
        val third = ReleaseCatalog(this, storage, api) { now }
        third.enter(repo).join()
        repeat(4) {
            if (third.states.value.getValue(repo).items.size == 1) third.more(repo).join()
        }
        assertEquals(listOf(1L, 4L), third.states.value.getValue(repo).items.map { it.id })
        assertEquals(listOf(1, 2, 3, 4), calls)
    }

    @Test
    fun lateResponseCannotResurrectRemovedRepositoryOrReportAnErrorAfterLeaving() = runTest {
        val storage = Store()
        val start = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val client = ReleaseCatalog(this, storage, GitHubApi { _, _, _ ->
            start.complete(Unit)
            withContext(NonCancellable) { gate.await() }
            page(1)
        }) { now }
        val job = client.enter(repo)
        start.await()
        client.remove(repo)
        gate.complete(Unit)
        job.join()
        assertTrue(storage.pages.isEmpty())
        assertFalse(repo in client.states.value)
        assertNull(client.notice.value)
    }

    @Test
    fun shiftedPagesAreCheckedAtTheNewBoundaryEvenWithAllBodiesCached() = runTest {
        val storage = Store()
        var shift = 0
        val calls = mutableListOf<Int>()
        val client = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            val n = url.substringAfter("&page=", "1").toInt()
            calls += n
            val start = 101 + (n - 1) * 50 - shift
            val body = (start..minOf(start + 49, 250)).joinToString(",", "[", "]") {
                page(it).text.drop(1).dropLast(1)
            }
            page(start, if (start + 49 < 250) n + 1 else null).copy(text = body)
        }) { now }
        client.enter(repo).join()
        repeat(2) { client.more(repo).join() }
        fun state() = client.states.value.getValue(repo)
        assertEquals(150, state().items.size)
        shift = 3
        client.refresh(repo).join()
        assertEquals(153, state().items.size)
        assertEquals(50, state().nextAt)
        repeat(3) { client.more(repo).join() }
        assertEquals(listOf(1, 2, 3, 1, 2, 3, 4), calls)
        assertEquals((98L..250L).toList(), state().items.map { it.id })
        assertNull(state().nextAt)
        assertTrue(storage.snapshot.history.parts.none { it.pending })
    }

    @Test
    fun anOfflineReaderCanContinueThroughHistoryWithoutRetryingTheNetwork() = runTest {
        val storage = Store()
        val warm = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            val n = url.substringAfter("&page=", "1").toInt()
            page(n, if (n == 3) null else n + 1)
        }) { now }
        warm.enter(repo).join()
        repeat(2) { warm.more(repo).join() }
        val saved = storage.snapshot
        now += 4_000_000L
        var calls = 0
        val offline = ReleaseCatalog(this, storage, GitHubApi { _, _, _ ->
            calls++
            HttpTextResponse(0, "", "offline")
        }) { now }
        offline.enter(repo).join()
        repeat(3) { offline.more(repo).join() }
        assertEquals(1, calls)
        assertEquals(saved, storage.snapshot)
        assertEquals(listOf(1L, 2L, 3L), offline.states.value.getValue(repo).items.map { it.id })
    }

    @Test
    fun failedRevalidationStillAllowsReadingTheRestOfTheCacheWithoutNetwork() = runTest {
        val storage = Store()
        var offline = false
        val calls = mutableListOf<Int>()
        val api = GitHubApi { url, _, _ ->
            val n = url.substringAfter("&page=", "1").toInt()
            calls += n
            if (offline && n > 1) HttpTextResponse(503, "") else page(n, if (n < 3) n + 1 else null)
        }
        val warm = ReleaseCatalog(this, storage, api) { now }
        warm.enter(repo).join()
        repeat(2) { warm.more(repo).join() }
        now += 4_000_000L
        offline = true
        val reader = ReleaseCatalog(this, storage, api) { now }
        reader.enter(repo).join()
        reader.more(repo).join()
        val failed = reader.states.value.getValue(repo)
        assertNotNull(failed.appendFailure)
        assertEquals(2, failed.nextAt)
        reader.more(repo).join()
        assertEquals(listOf(1L, 2L, 3L), reader.states.value.getValue(repo).items.map { it.id })
        assertEquals(listOf(1, 2, 3, 1, 2), calls)
    }

    @Test
    fun anUnreadableCacheEntryDoesNotLoopWhenItsNetworkRequestAlsoFails() = runTest {
        val storage = Store()
        var offline = false
        val api = GitHubApi { url, _, _ ->
            if (offline) HttpTextResponse(503, "")
            else if ("&page=2" in url) page(2) else page(1, 2)
        }
        val warm = ReleaseCatalog(this, storage, api) { now }
        warm.enter(repo).join()
        warm.more(repo).join()
        storage.pages.remove(storage.snapshot.history.parts.last().key)
        offline = true
        val reader = ReleaseCatalog(this, storage, api) { now }
        reader.enter(repo).join()
        reader.more(repo).join()
        val failed = reader.states.value.getValue(repo)
        assertNotNull(failed.appendFailure)
        assertNull(failed.nextAt)
        val reads = storage.reads
        reader.more(repo).join()
        assertEquals(reads, storage.reads)
        offline = false
        reader.more(repo, manual = true).join()
        assertEquals(listOf(1L, 2L), reader.states.value.getValue(repo).items.map { it.id })
        assertNull(reader.states.value.getValue(repo).appendFailure)
    }

    @Test
    fun returningToListDuringAppendSuppressesLateFailureAndStopsPrefetch() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val client = ReleaseCatalog(this, Store(), GitHubApi { url, _, _ ->
            if ("&page=2" in url) {
                started.complete(Unit)
                withContext(NonCancellable) { gate.await() }
                HttpTextResponse(429, "")
            } else if ("releases?" in url) page(1, 2) else stars
        }) { now }
        client.enter(repo).join()
        val append = client.more(repo)
        started.await()
        client.visible(emptyList())
        gate.complete(Unit)
        append.join()
        assertNull(client.notice.value)
        assertFalse(client.states.value.getValue(repo).appending)
    }

    @Test
    fun aFailedAppendWriteDoesNotTriggerEndlessPrefetchOfTheSamePage() = runTest {
        val storage = Store()
        val calls = mutableListOf<Int>()
        val client = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            val number = url.substringAfter("&page=", "1").toInt()
            calls += number
            page(number, if (number < 3) number + 1 else null)
        }) { now }
        client.enter(repo).join()
        val original = storage.snapshot
        storage.reject = true
        repeat(3) { client.more(repo).join() }
        assertEquals(listOf(1, 2, 3), calls)
        assertEquals(listOf(1L, 2L, 3L), client.states.value.getValue(repo).items.map { it.id })
        assertEquals(original, storage.snapshot)
        assertNull(client.states.value.getValue(repo).nextAt)
    }

    @Test
    fun failureOnDiskLeavesThePreviousRecordExpired() = runTest {
        val storage = Store()
        var calls = 0
        val client = ReleaseCatalog(this, storage, GitHubApi { _, _, _ -> page(++calls) }) { now }
        client.enter(repo).join()
        val original = storage.snapshot
        now += 3_600_000
        storage.reject = true
        client.enter(repo).join()
        assertEquals(original, storage.snapshot)
        assertEquals("v2", client.states.value.getValue(repo).latest?.title)
        storage.reject = false
        client.enter(repo).join()
        assertEquals(3, calls)
        assertEquals("v3", storage.snapshot.history.latest?.title)
    }

    @Test
    fun reentryReadsThePublishedPageWhenBackCancelsTheRefreshReply() = runTest {
        val storage = Store()
        var response = page(1, asset = false)
        val client = ReleaseCatalog(this, storage, GitHubApi { _, _, _ -> response }) { now }
        fun state() = client.states.value.getValue(repo)
        client.enter(repo).join()
        assertTrue(state().items.isEmpty())

        storage.afterPublish = { client.visible(emptyList()) }
        response = page(1)
        val refresh = client.refresh(repo)
        refresh.join()
        assertTrue(refresh.isCancelled)
        response = HttpTextResponse(0, "", "offline")
        client.enter(repo).join()
        assertEquals(listOf(1L), state().items.map { it.id })
        assertNull(state().failure)

        response = page(1, asset = false)
        client.refresh(repo).join()
        response = HttpTextResponse(0, "", "offline")
        client.enter(repo).join()
        assertTrue(state().items.isEmpty())
        assertNull(state().latest)
        assertTrue(state().hasRecords)
    }

    @Test
    fun offlineRefreshAdoptsAReplacedFirstPageAndReadsTheNewTailOnDemand() = runTest {
        val storage = Store()
        var response = page(1, asset = false)
        val reader = ReleaseCatalog(this, storage, GitHubApi { _, _, _ -> response }) { now }
        fun state() = reader.states.value.getValue(repo)
        reader.enter(repo).join()
        val writer = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            if ("&page=2" in url) page(2) else page(1, 2)
        }) { now }
        writer.enter(repo).join()
        writer.refresh(repo).join()
        writer.more(repo).join()

        response = HttpTextResponse(0, "", "offline")
        reader.refresh(repo).join()
        assertNotNull(state().failure)
        assertEquals(listOf(1L), state().items.map { it.id })
        assertEquals(1L, state().latest?.id)
        assertEquals(1, state().nextAt)
        reader.more(repo).join()
        assertEquals(listOf(1L, 2L), state().items.map { it.id })
        assertFalse(state().hasMore)
    }

    @Test
    fun incompleteReplacementKeepsTheVisibleListAndCanBeRetriedOffline() = runTest {
        val storage = Store()
        var response = page(1)
        val reader = ReleaseCatalog(this, storage, GitHubApi { _, _, _ -> response }) { now }
        fun state() = reader.states.value.getValue(repo)
        reader.enter(repo).join()
        val writer = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            if ("&page=2" in url) page(3) else page(2, 2, asset = false)
        }) { now }
        writer.enter(repo).join()
        writer.refresh(repo).join()
        writer.more(repo).join()
        val key = storage.snapshot.history.parts.last().key
        val body = assertNotNull(storage.pages.remove(key))
        response = HttpTextResponse(0, "", "offline")
        reader.refresh(repo).join()
        assertEquals(1L, state().latest?.id)
        assertEquals(listOf(1L), state().items.map { it.id })
        storage.pages[key] = body
        reader.refresh(repo).join()
        assertEquals(3L, state().latest?.id)
        assertEquals(listOf(3L), state().items.map { it.id })
    }

    @Test
    fun leavingDuringAReplacementReadDoesNotMarkTheOldListAsCurrent() = runTest {
        val storage = Store()
        var response = page(1)
        val reader = ReleaseCatalog(this, storage, GitHubApi { _, _, _ -> response }) { now }
        reader.enter(repo).join()
        val writer = ReleaseCatalog(this, storage, GitHubApi { _, _, _ -> page(2) }) { now }
        writer.enter(repo).join()
        writer.refresh(repo).join()
        response = HttpTextResponse(0, "", "offline")
        storage.afterRead = { reader.visible(emptyList()) }
        val refresh = reader.refresh(repo)
        refresh.join()
        assertTrue(refresh.isCancelled)
        storage.afterRead = {}
        reader.enter(repo).join()
        val state = reader.states.value.getValue(repo)
        assertEquals(listOf(2L), state.items.map { it.id })
        assertNull(state.failure)
    }

    @Test
    fun onlyAValidatedEmptyResponseCanClearTheVisibleHistoryOffline() = runTest {
        val storage = Store()
        var response = page(1)
        val reader = ReleaseCatalog(this, storage, GitHubApi { _, _, _ -> response }) { now }
        reader.enter(repo).join()
        response = HttpTextResponse(0, "", "offline")
        storage.snapshot = CacheSnapshot(revision = "damaged")
        reader.refresh(repo).join()
        assertEquals(listOf(1L), reader.states.value.getValue(repo).items.map { it.id })

        val writer = ReleaseCatalog(this, storage, GitHubApi { _, _, _ -> HttpTextResponse(200, "[]") }) { now }
        writer.enter(repo).join()
        reader.refresh(repo).join()
        val state = reader.states.value.getValue(repo)
        assertTrue(state.items.isEmpty())
        assertFalse(state.hasRecords)
        assertNull(state.latest)
    }

    @Test
    fun offlineRefreshPreservesPagesThatCouldNotBeSaved() = runTest {
        val storage = Store()
        var offline = false
        val client = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            if (offline) HttpTextResponse(0, "", "offline")
            else if ("&page=2" in url) page(2) else page(1, 2)
        }) { now }
        client.enter(repo).join()
        storage.reject = true
        client.more(repo).join()
        val before = client.states.value.getValue(repo)
        assertEquals(listOf(1L, 2L), before.items.map { it.id })
        offline = true
        client.refresh(repo).join()
        val after = client.states.value.getValue(repo)
        assertNotNull(after.failure)
        assertEquals(before.items, after.items)
        assertEquals(before.scrollToTop, after.scrollToTop)
    }

    @Test
    fun refreshAfterAnAppendWriteFailureRepairsTheDiskInPageOrder() = runTest {
        val storage = Store()
        val calls = mutableListOf<Int>()
        val api = GitHubApi { url, _, _ ->
            val n = url.substringAfter("&page=", "1").toInt()
            calls += n
            page(n, if (n < 3) n + 1 else null)
        }
        val client = ReleaseCatalog(this, storage, api) { now }
        fun state() = client.states.value.getValue(repo)
        client.enter(repo).join()
        val original = storage.snapshot
        storage.reject = true
        client.more(repo).join()
        storage.reject = false
        client.more(repo).join()
        assertEquals(listOf(1L, 2L, 3L), state().items.map { it.id })
        assertEquals(original, storage.snapshot)

        client.refresh(repo).join()
        assertEquals(listOf(1L, 2L, 3L), state().items.map { it.id })
        assertEquals(1, storage.snapshot.history.parts.size)
        assertEquals(1, state().nextAt)
        repeat(2) {
            client.more(repo).join()
            assertTrue(storage.snapshot.history.parts.all { it.key in storage.pages })
        }
        assertEquals(listOf(1, 2, 3, 1, 2, 3), calls)
        assertNull(state().nextAt)
        val other = ReleaseCatalog(this, storage, api) { now }
        other.enter(repo).join()
        repeat(2) { other.more(repo).join() }
        assertEquals(listOf(1L, 2L, 3L), other.states.value.getValue(repo).items.map { it.id })
        assertEquals(6, calls.size)
    }

    @Test
    fun offlineReentryPreservesTheFirstPageAfterAWriteFailure() = runTest {
        val storage = Store().apply { reject = true }
        var offline = false
        val client = ReleaseCatalog(this, storage, GitHubApi { _, _, _ ->
            if (offline) HttpTextResponse(0, "", "offline") else page(42)
        }) { now }
        client.enter(repo).join()
        assertEquals(42L, client.states.value.getValue(repo).latest?.id)
        client.leave()
        offline = true
        client.enter(repo).join()
        val state = client.states.value.getValue(repo)
        assertEquals(42L, state.latest?.id)
        assertEquals(listOf(42L), state.items.map { it.id })
        assertNotNull(state.failure)
    }

    @Test
    fun refreshCanReuseTheNextPageCachedByTheOtherClient() = runTest {
        val storage = Store()
        val calls = mutableListOf<Int>()
        val api = GitHubApi { url, _, _ ->
            val n = if ("&page=2" in url) 2 else 1
            calls += n
            if (n == 2) page(2) else page(1, 2)
        }
        val first = ReleaseCatalog(this, storage, api) { now }
        val other = ReleaseCatalog(this, storage, api) { now }
        first.enter(repo).join()
        other.enter(repo).join()
        other.more(repo).join()
        first.refresh(repo).join()
        first.more(repo).join()
        assertEquals(listOf(1L, 2L), first.states.value.getValue(repo).items.map { it.id })
        assertEquals(listOf(1, 2, 1), calls)
    }

    @Test
    fun reopeningTheVersionCachePreservesUnwrittenMetadataWithoutExtendingItsLifetime() = runTest {
        val storage = Store()
        var requests = 0
        val client = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            if ("releases?" in url) page(1) else if (++requests == 1) stars else HttpTextResponse(503, "")
        }) { now }
        client.enter(repo).join()
        storage.reject = true
        client.visible(listOf(repo)).joinAll()
        client.enter(repo).join()
        client.refresh(repo).join()
        client.visible(listOf(repo)).joinAll()
        val row = client.states.value.getValue(repo)
        assertEquals(99, row.stars)
        assertEquals("Adreno drivers", row.description)
        assertNull(storage.snapshot.metadata)
        assertEquals(2, requests)
    }

    @Test
    fun freshOlderDiskSnapshotDoesNotReplaceANewerInMemoryResult() = runTest {
        val storage = Store()
        var value = 1
        val client = ReleaseCatalog(this, storage, GitHubApi { _, _, _ -> page(value) }) { now }
        client.enter(repo).join()
        val original = storage.snapshot
        now += 100
        value = 2
        storage.reject = true
        client.refresh(repo).join()
        assertEquals(original, storage.snapshot)
        assertEquals(2L, client.states.value.getValue(repo).latest?.id)
        storage.reject = false
        client.leave()
        client.enter(repo).join()
        assertEquals(listOf(2L), client.states.value.getValue(repo).items.map { it.id })
        assertEquals(2L, storage.snapshot.history.latest?.id)
    }

    @Test
    fun pendingRefreshKeepsUnpersistedPageUntilReplacementIsReady() = runTest {
        val storage = Store()
        val request = CompletableDeferred<Unit>()
        val response = CompletableDeferred<Unit>()
        var slow = false
        val client = ReleaseCatalog(this, storage, GitHubApi { url, _, _ ->
            if (slow) {
                request.complete(Unit)
                response.await()
                HttpTextResponse(503, "")
            } else if ("&page=2" in url) page(2) else page(1, 2)
        }) { now }
        client.enter(repo).join()
        storage.reject = true
        client.more(repo).join()
        slow = true
        val refresh = client.refresh(repo)
        request.await()
        val pending = client.states.value.getValue(repo)
        response.complete(Unit)
        refresh.join()
        assertTrue(pending.refreshing)
        assertEquals(listOf(1L, 2L), pending.items.map { it.id })
    }
}
