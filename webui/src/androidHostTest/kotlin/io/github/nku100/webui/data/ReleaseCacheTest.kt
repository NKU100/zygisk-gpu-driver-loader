package io.github.nku100.webui.data

import io.github.nku100.webui.platform.ShellResult
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ReleaseCacheTest {
    private val repo = "Example/Drivers"
    private val page = DriverSources.parsePage(repo, """[{
        "id":17,"tag_name":"test","body":"${"大".repeat(100000)}",
        "assets":[{"name":"file.zip","size":10,
        "browser_download_url":"https://github.com/example/drivers/releases/download/test/file.zip"}]
    }]""", null, null)

    private class Sandbox(val base: File) : FileStore {
        var interruptWrite = false
        override suspend fun exists(path: String) = File(path).exists()
        override suspend fun read(path: String) = File(path).readText()
        override suspend fun write(path: String, content: String) {
            if (interruptWrite && content.length < 1000) {
                File(path).writeText(content.take(40))
                error("interrupted")
            }
            File(path).writeText(content)
        }

        fun cache(shell: String = "") = ReleaseCache(base.path, this) { command ->
            // Exercise serial interleavings on hosts without the Android flock applet.
            val process = ProcessBuilder("/bin/sh", "-c", "flock() { : >&9; }\n$shell\n$command").start()
            val message = process.errorStream.bufferedReader().readText()
            ShellResult(process.waitFor(), process.inputStream.bufferedReader().readText(), message)
        }
    }

    private fun scenario(block: suspend Sandbox.() -> Unit) = runBlocking {
        val base = Files.createTempDirectory("repo cache ").toFile()
        try {
            Sandbox(base).block()
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun starOnlyFilesKeepTheirCountUntilDescriptionIsFetched() = scenario {
        val disk = cache()
        val snapshot = disk.open(repo)
        val index = base.walk().single { it.name == "stars" }
        index.appendText("""{"count":77,"checkedAt":234}""")
        val old = disk.open(repo)
        assertEquals(RepositoryMetadata(77, 234), old.metadata)
        assertEquals(snapshot.metadataRevision, old.metadataRevision)
        val refreshed = RepositoryMetadata(78, 235, "GPU 驱动")
        disk.publishMetadata(repo, old, refreshed)
        assertEquals(refreshed, cache().open(repo).metadata)
    }

    @Test
    fun twoClientsShareImmutablePagesAndStarsWithIndependentRevisions() = scenario {
        val apk = cache()
        val web = cache()
        val original = apk.open(repo)
        assertEquals(original, web.open(repo.lowercase()))
        val part = page.slice(cacheToken(), 1, 42)
        val history = original.history.merge(part)
        apk.publish(repo, original, history, part, page)
        web.publishMetadata(repo, original, RepositoryMetadata(123, 57))
        val current = web.open(repo)
        assertEquals(RepositoryMetadata(123, 57), current.metadata)
        assertEquals(history, current.history)
        assertEquals(page, web.read(repo, part))
        val stale = part.copy(key = cacheToken())
        assertFailsWith<CacheConflict> { web.publish(repo, original, original.history.merge(stale), stale, page) }
        assertFailsWith<CacheConflict> { apk.publishMetadata(repo, original, RepositoryMetadata(0, 1)) }
        assertEquals(current, apk.open(repo))
        assertTrue(base.walk().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun removalAndReadditionInvalidateBothOutstandingWrites() = scenario {
        val first = cache().open(repo)
        cache().remove(repo.lowercase())
        val next = cache().open(repo)
        assertNotEquals(first.revision, next.revision)
        val part = page.slice(cacheToken(), 1, 42)
        assertFailsWith<CacheConflict> { cache().publish(repo, first, first.history.merge(part), part, page) }
        assertFailsWith<CacheConflict> { cache().publishMetadata(repo, first, RepositoryMetadata(2, 5)) }
        assertEquals(next, cache().open(repo))
        assertFails { cache().remove("owner/..") }
    }

    @Test
    fun failedIndexRenameRemovesOnlyTheUnpublishedPage() = scenario {
        val disk = cache()
        val empty = disk.open(repo)
        val old = page.slice(cacheToken(), 1, 42)
        disk.publish(repo, empty, empty.history.merge(old), old, page)
        val saved = disk.open(repo)
        val newer = page.slice(cacheToken(), 1, 99)
        val blocked = cache("""mv() { [ "$2" != versions ] && command mv "$@"; }""")
        assertFails { blocked.publish(repo, saved, saved.history.merge(newer), newer, page) }
        assertEquals(saved, disk.open(repo))
        assertEquals(page, disk.read(repo, old))
        assertTrue(base.walk().none { it.name == newer.key || it.name.endsWith(".tmp") })
    }

    @Test
    fun lostAcknowledgementAfterIndexRenameKeepsThePublishedPage() = scenario {
        val disk = cache()
        val empty = disk.open(repo)
        val part = page.slice(cacheToken(), 1, 42)
        val uncertain = cache("""mv() { command mv "$@" && [ "$2" != versions ]; }""")
        assertFails { uncertain.publish(repo, empty, empty.history.merge(part), part, page) }
        assertEquals(part, disk.open(repo).history.parts.single())
        assertEquals(page, disk.read(repo, part))
    }

    @Test
    fun failedWriteAndCorruptionDoNotAdvanceCacheAgeOrAllowForeignUrls() = scenario {
        val disk = cache()
        val first = disk.open(repo)
        val part = page.slice(cacheToken(), 1, 42)
        disk.publish(repo, first, first.history.merge(part), part, page)
        val saved = disk.open(repo)
        val newer = page.slice(cacheToken(), 1, 99)
        interruptWrite = true
        assertFails { disk.publish(repo, saved, saved.history.merge(newer), newer, page) }
        assertEquals(saved, disk.open(repo))
        assertEquals(page, disk.read(repo, part))
        val data = base.walk().single { it.name == part.key }
        data.writeText(data.readText().replace("github.com/example/", "github.com/another/"))
        assertFails { disk.read(repo, part) }
        data.writeText("broken")
        assertFails { disk.read(repo, part) }
        interruptWrite = false
        disk.publish(repo, saved, saved.history.merge(newer), newer, page)
        assertEquals(99L, disk.open(repo).history.parts.single().checkedAt)
        assertTrue(!data.exists())
        val index = base.walk().single { it.name == "versions" }
        index.writeText("interrupted")
        val empty = disk.open(repo)
        assertEquals(ReleaseHistory(), empty.history)
        disk.publish(repo, empty, empty.history.merge(part), part, page)
        assertEquals(page, disk.read(repo, part))
    }
}
