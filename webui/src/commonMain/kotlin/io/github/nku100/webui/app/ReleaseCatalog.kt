package io.github.nku100.webui.app

import io.github.nku100.webui.data.CacheConflict
import io.github.nku100.webui.data.CacheSnapshot
import io.github.nku100.webui.data.DriverRelease
import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.data.GitHubApi
import io.github.nku100.webui.data.GitHubFailure
import io.github.nku100.webui.data.RateLimit
import io.github.nku100.webui.data.ReleaseCache
import io.github.nku100.webui.data.ReleaseRef
import io.github.nku100.webui.data.ReleaseSlice
import io.github.nku100.webui.data.ReleaseStorage
import io.github.nku100.webui.data.cacheToken
import io.github.nku100.webui.data.rateLimit
import io.github.nku100.webui.platform.PlatformBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class CatalogProblem(val limit: RateLimit? = null)

internal data class ReleaseState(
    val latest: ReleaseRef? = null,
    val stars: Int? = null,
    val description: String = "",
    val items: List<DriverRelease> = emptyList(),
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val appending: Boolean = false,
    val hasRecords: Boolean = false,
    val hasMore: Boolean = false,
    val nextAt: Int? = null,
    val failure: CatalogProblem? = null,
    val appendFailure: CatalogProblem? = null,
    val scrollToTop: Int = 0,
)

private const val HOUR = 3_600_000L
private const val FILTERED_PAGE_LIMIT = 2
private class CoolingDown : Exception()

/** Confined to the view-model scope. All screens share the same in-flight work and rate limit. */
internal class ReleaseCatalog(
    private val scope: CoroutineScope,
    private val storage: ReleaseStorage = ReleaseCache(),
    private val api: GitHubApi = GitHubApi(),
    private val now: () -> Long = PlatformBridge::currentTimeMillis,
) {
    private val entries = mutableMapOf<String, Entry>()
    private val permits = Semaphore(2)
    private val _states = MutableStateFlow<Map<String, ReleaseState>>(emptyMap())
    val states = _states.asStateFlow()
    private val _notice = MutableStateFlow<CatalogProblem?>(null)
    val notice = _notice.asStateFlow()
    private var limit: RateLimit? = null
    private var consecutiveLimits = 0
    private var screen: String? = null
    private var notified = false
    private val visited = mutableSetOf<String>()

    private fun entry(name: String): Entry {
        val key = requireNotNull(DriverSources.identity(name))
        return entries.getOrPut(key) { Entry(requireNotNull(DriverSources.normalize(name)), key) }
    }

    fun dismiss() { _notice.value = null }

    fun leave() = switchTo(null)

    private fun switchTo(key: String?) {
        if (screen == key) return
        entries[screen]?.stopReading()
        if (key == null) entries.values.forEach { it.cancel() }
        screen = key
        visited.clear()
        notified = false
        dismiss()
    }

    fun visible(names: List<String>): List<Job> {
        switchTo("")
        val visible = names.map(::entry).filter { visited.add(it.key) }
        val requests = visible.map { it.loadFirst() }
        return requests + visible.map { it.loadMetadata() }
    }

    fun enter(repo: String, resume: Boolean = false): Job {
        val item = entry(repo)
        switchTo(item.key)
        if (resume && _states.value[item.key]?.items?.isNotEmpty() == true) return completed()
        return item.loadFirst()
    }

    fun refresh(repo: String): Job {
        val item = entry(repo)
        if (screen != item.key) return completed()
        notified = false
        dismiss()
        return item.loadFirst(force = true)
    }

    fun more(repo: String, manual: Boolean = false): Job {
        val item = entry(repo)
        return if (screen == item.key) item.loadNext(manual) else completed()
    }

    suspend fun remove(repo: String) {
        val key = requireNotNull(DriverSources.identity(repo))
        entries.remove(key)?.cancel()
        visited.remove(key)
        _states.value -= key
        optional { storage.remove(repo) }
    }

    private fun completed(): Job = Job().apply { complete() }

    private fun notify(key: String, failure: CatalogProblem) {
        if (screen != "" && screen != key) return
        if (!notified || (_notice.value != null && failure.limit != null)) _notice.value = failure
        notified = true
    }

    private fun cooldown() = limit?.takeIf { it.until > now() }

    private suspend fun <T> request(block: suspend () -> T): T = permits.withPermit {
        if (cooldown() != null) throw CoolingDown()
        try {
            block().also { if (cooldown() == null) consecutiveLimits = 0 }
        } catch (error: GitHubFailure) {
            currentCoroutineContext().ensureActive()
            val active = cooldown()
            val received = error.response.rateLimit(now(), consecutiveLimits)
            if (received != null) {
                if (active == null) consecutiveLimits++
                if (active == null || received.until > active.until) limit = received
            }
            throw error
        }
    }

    private fun fresh(checkedAt: Long, ttl: Long) = checkedAt > 0 && now() - checkedAt in 0 until ttl

    private inner class Entry(val repo: String, val key: String) {
        private var snapshot = CacheSnapshot()
        private var opened = false
        private val pages = mutableMapOf<String, List<DriverRelease>>()
        private var first: Job? = null
        private var metadataJob: Job? = null
        private var append: Job? = null
        private var state = ReleaseState()
        private var failedPartKey: String? = null
        private val parts get() = snapshot.history.parts

        fun cancel() {
            first?.cancel()
            metadataJob?.cancel()
            append?.cancel()
        }

        fun stopReading() {
            append?.cancel()
            if (state.refreshing) first?.cancel()
        }

        private fun show(next: ReleaseState = state) {
            if (entries[key] !== this) return
            val visible = parts.flatMap { part ->
                val releases = pages[part.key] ?: return@flatMap emptyList()
                val ids = part.refs.mapTo(mutableSetOf()) { it.id }
                releases.filter { it.id in ids }
            }.sortedByDescending { it.publishedAt }
            val step = nextStep(next)
            state = next.copy(
                latest = snapshot.history.latest,
                stars = snapshot.metadata?.stars,
                description = snapshot.metadata?.description.orEmpty(),
                items = visible,
                hasRecords = parts.any { it.refs.isNotEmpty() },
                hasMore = step != null || next.appendFailure != null,
                nextAt = step?.before?.takeUnless {
                    step.requiresSwipe || next.appending || next.loading || next.refreshing
                },
            )
            _states.value += key to state
        }

        private suspend fun open() {
            val cached = optional { storage.open(repo) } ?: return
            snapshot = cached
            opened = true
            pages.keys.retainAll(parts.map { it.key }.toSet())
            show()
        }

        private suspend fun read(part: ReleaseSlice): Boolean {
            if (pages.containsKey(part.key)) return true
            val page = optional { storage.read(repo, part) } ?: return false
            currentCoroutineContext().ensureActive()
            if (part !in parts) return false
            pages[part.key] = page.releases
            show()
            return true
        }

        fun loadFirst(force: Boolean = false): Job {
            val running = first?.takeIf { it.isActive }
            if (running != null && (!force || state.refreshing)) {
                val cached = parts.firstOrNull()
                if (screen == key && cached != null && cached.key !in pages) {
                    return scope.launch {
                        read(cached)
                        running.join()
                    }
                }
                return running
            }
            running?.cancel()
            val older = append
            older?.cancel()
            return scope.launch {
                running?.join()
                older?.join()
                show(state.copy(loading = !force, refreshing = force, failure = null, appendFailure = null))
                try {
                    if (!opened || force) open()
                    val cached = parts.firstOrNull()
                    val valid = cached != null && (screen != key || read(cached))
                    if (screen == key && valid) {
                        // The newest downloadable release may be beyond a fully filtered first page.
                        val latest = snapshot.history.latest
                        if (latest != null && state.items.firstOrNull()?.id != latest.id) {
                            parts.firstOrNull { latest in it.refs }?.let { read(it) }
                        }
                    }
                    if (force || !valid || !fresh(cached.checkedAt, HOUR)) {
                        fetch(1)
                        if (force) show(state.copy(scrollToTop = state.scrollToTop + 1))
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    val problem = CatalogProblem(cooldown())
                    show(state.copy(failure = problem))
                    notify(key, problem)
                } finally {
                    show(state.copy(loading = false, refreshing = false))
                }
            }.also { first = it }
        }

        fun loadMetadata(): Job {
            metadataJob?.takeIf { it.isActive }?.let { return it }
            return scope.launch {
                first?.join()
                val cached = snapshot.metadata
                if (cached?.description != null && fresh(cached.checkedAt, 24 * HOUR)) return@launch
                val result = optional { request { api.metadata(repo) } }
                currentCoroutineContext().ensureActive()
                if (result == null) {
                    cooldown()?.let { notify(key, CatalogProblem(it)) }
                    return@launch
                }
                val data = result.copy(checkedAt = now())
                val revision = optional { storage.publishMetadata(repo, snapshot, data) }
                currentCoroutineContext().ensureActive()
                snapshot = if (revision != null) snapshot.copy(metadata = data, metadataRevision = revision)
                    else snapshot.copy(metadata = result)
                show()
            }.also { metadataJob = it }
        }

        // Page boundaries are API boundaries. Cached rows beyond an unverified
        // boundary remain readable, but must not delay revalidation until the old tail.
        private fun nextStep(view: ReleaseState): Step? {
            val offline = view.failure != null || view.appendFailure != null
            var before = 0
            var filtered = 0
            // Count consecutive API pages after filtering and deduplication, even on re-entry.
            // Cached content remains readable without spending another GitHub request.
            fun step(part: ReleaseSlice?, page: Int?) =
                Step(before, part, page, requiresSwipe = page != null && filtered >= FILTERED_PAGE_LIMIT)

            for ((index, part) in parts.withIndex()) {
                val count = part.refs.count { it.title != null }
                if (index > 0) {
                    val missing = count > 0 && part.key !in pages
                    // A failed revalidation must not block other readable pages while offline.
                    if (missing && view.appendFailure != null && part.key == failedPartKey) return null
                    val verify = part.pending || !fresh(part.checkedAt, HOUR)
                    if (missing || (!offline && verify)) {
                        val number = if (part.pending) snapshot.history.nextPage else part.page
                        return step(part, if (offline || !verify) null else number)
                    }
                }
                before += count
                filtered = if (count == 0) filtered + 1 else 0
            }
            if (offline) return null
            return snapshot.history.nextPage?.let { step(null, it) }
        }

        fun loadNext(manual: Boolean): Job {
            append?.takeIf { it.isActive }?.let { return it }
            if (first?.isActive == true) return completed()
            val initial = if (manual) state.copy(appendFailure = null, failure = null) else state
            val step = nextStep(initial) ?: return completed()
            if (step.requiresSwipe && !manual) return completed()
            return scope.launch {
                show(initial.copy(appending = true))
                try {
                    val hit = step.part?.let { read(it) } ?: false
                    val number = step.page ?: if (!hit) step.part?.page else null
                    if (number != null) {
                        if (initial.failure != null || initial.appendFailure != null) error("No cached page")
                        fetch(number)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    val problem = CatalogProblem(cooldown())
                    failedPartKey = step.part?.key
                    show(state.copy(appendFailure = problem))
                    if (problem.limit != null && screen == key) notify(key, problem)
                } finally {
                    show(state.copy(appending = false))
                }
            }.also { append = it }
        }

        private suspend fun fetch(number: Int) {
            val page = request { api.releases(repo, number) }
            currentCoroutineContext().ensureActive()
            val part = page.slice(cacheToken(), number, now())
            val old = snapshot
            val merged = old.history.merge(part)
            val saved = try {
                if (!opened) false else {
                    storage.publish(repo, old, merged, part, page)
                    true
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: CacheConflict) {
                open()
                if (screen == key) parts.firstOrNull()?.let { read(it) }
                return
            } catch (_: Exception) {
                false
            }
            currentCoroutineContext().ensureActive()
            // A failed write leaves the disk revision and TTL untouched. The current
            // reader can still advance past the page it just fetched without looping.
            if (!saved) opened = false
            snapshot = snapshot.copy(history = merged, revision = if (saved) part.key else old.revision)
            pages.keys.retainAll(parts.map { it.key }.toSet())
            pages[part.key] = page.releases
            show()
        }
    }

    private data class Step(
        val before: Int,
        val part: ReleaseSlice?,
        val page: Int?,
        val requiresSwipe: Boolean,
    )
}

private suspend fun <T> optional(block: suspend () -> T): T? = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null
}
