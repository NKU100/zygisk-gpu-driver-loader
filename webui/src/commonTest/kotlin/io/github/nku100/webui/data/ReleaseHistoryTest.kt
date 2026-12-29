package io.github.nku100.webui.data

import io.github.nku100.webui.platform.HttpTextResponse
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ReleaseHistoryTest {
    private val repo = "Owner/Repo"
    private fun slice(page: Int, ids: Iterable<Int>, key: String = "old$page", end: Boolean = false) =
        ReleaseSlice(key, page, if (end) null else page + 1, 100, ids.map { ReleaseRef(it.toLong(), "v$it", "") })
    private val old = ReleaseHistory(listOf(slice(1, 1..50), slice(2, 51..100), slice(3, 101..150, end = true)))
    private val ReleaseHistory.ids get() = parts.flatMap { it.refs.map { row -> row.id.toInt() } }

    @Test fun additionsAndRemovalsKeepTheContiguousTailUntilRechecked() {
        val added = old.merge(slice(1, -2..47, "new"))
        assertEquals((-2..150).toList(), added.ids)
        assertTrue(added.parts.drop(1).all { it.pending })
        val second = added.merge(slice(2, 48..97, "new2"))
        assertEquals(added.ids, second.ids)
        assertFalse(second.parts[1].pending)
        assertTrue(second.parts[2].pending)
        val removed = old.merge(slice(1, 3..52, "new"))
        assertEquals((3..150).toList(), removed.ids)
        assertTrue(removed.parts.last().pending)
    }

    @Test fun sameIdsReplaceMetadataAndKeepHistoricalTimes() {
        val newer = slice(1, 1..50, "new")
        val updated = newer.copy(checkedAt = 200, refs = listOf(ReleaseRef(1, null, "")) + newer.refs.drop(1))
        val result = old.merge(updated)
        assertEquals(150, result.ids.size)
        assertEquals(2L, result.latest?.id)
        assertEquals(old.parts.drop(1), result.parts.drop(1))
        assertEquals("new", result.parts.first().key)
    }

    @Test fun noAnchorConflictsAndTerminalPagesNeverExposeDisconnectedHistory() {
        assertEquals(50, old.merge(slice(1, 201..250)).ids.size)
        assertEquals(50, old.merge(slice(1, listOf(2, 1) + (3..50))).ids.size)
        assertEquals(20, old.merge(slice(1, 1..20, end = true)).ids.size)
        assertEquals(0, old.merge(slice(1, emptyList(), end = true)).ids.size)
        assertEquals(50, old.merge(slice(2, emptyList(), end = true)).ids.size)
        assertEquals((1..99).toList(), old.merge(slice(2, 50..99, end = true)).ids)
        assertFails { ReleaseHistory().merge(slice(3, 1..50)) }
    }

    @Test fun filteringCannotEndPaginationOrReorderTheAnchor() = runTest {
        val items = (1..50).joinToString(",") { id ->
            val zip = if (id == 45) "Linux-linux.zip" else "GPU.zip"
            val date = if (id == 6) "2026-02-01T00:00:00Z" else "2025-12-01T00:00:00Z"
            """{"id":$id,"tag_name":"v$id","published_at":"$date","prerelease":true,"assets":[
                {"name":"$zip","size":1,"browser_download_url":"https://github.com/Owner/Repo/releases/download/v$id/$zip"}]}"""
        }
        val link = """<https://api.github.com/repositories/123/releases?per_page=50&page=2>; rel="next", <https://api.github.com/repositories/123/releases?page=4>; rel="last""""
        val api = GitHubApi { _,_,_ -> HttpTextResponse(200, "[$items]", link = link) }
        val page = api.releases(repo, 1)
        assertEquals(2, page.nextPage)
        assertEquals(50, page.ids.size)
        assertEquals(49, page.releases.size)
        val result = ReleaseHistory().merge(page.slice("index", 1, 0))
        assertEquals(6L, result.latest?.id)
        assertEquals((1..50).toList(), result.ids)
        assertEquals("v6", result.latest?.title)
        assertTrue(page.releases.first().isPrerelease)
    }

    @Test fun malformedPayloadAndForeignOrLoopingLinksCannotReplaceData() = runTest {
        for (payload in listOf("{", "[", "[{}]", "[null]", """[{"id":1,"assets":"x"}]""", """[{"id":1},{"id":1}]""")) {
            val api = GitHubApi { _,_,_ -> HttpTextResponse(200, payload) }
            assertFails(payload) { api.releases(repo, 1) }
        }
        for (url in listOf("https://elsewhere.test/repos/Owner/Repo/releases?page=2",
            "https://api.github.com/repos/Owner/Other/releases?page=2",
            "https://api.github.com/repos/Owner/Repo/releases?page=1")) {
            val api = GitHubApi { _,_,_ -> HttpTextResponse(200, """[{"id":1,"assets":[]}]""", link = """<$url>; rel="next"""") }
            assertFails(url) { api.releases(repo, 1) }
        }
        assertEquals(emptyList(), GitHubApi { _,_,_ -> HttpTextResponse(200,"[]") }.releases(repo,1).ids)
    }

    @Test fun limitsDistinguishForbiddenAndRespectBothWaits() {
        assertNull(HttpTextResponse(403, """{"message":"Forbidden"}""").rateLimit(10_000))
        val primary = HttpTextResponse(403, "", remaining = 0, resetSeconds = 50)
        assertEquals(50_000L, primary.rateLimit(10_000)?.until)
        assertEquals(90_000L, primary.copy(retryAfter = 80).rateLimit(10_000)?.until)
        val secondary = HttpTextResponse(403, """{"message":"secondary rate limit"}""")
        assertEquals(70_000L, secondary.rateLimit(10_000)?.until)
        assertFalse(secondary.rateLimit(10_000)!!.known)
        assertEquals(130_000L, HttpTextResponse(429, "").rateLimit(10_000, 1)?.until)
        assertNull(HttpTextResponse(200, "[]", remaining = 0).rateLimit(10_000))
    }
}
