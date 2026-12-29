package io.github.nku100.webui.data

import io.github.nku100.webui.platform.HttpTextResponse
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriverSourcesTest {
    @Test
    fun downloadsRequireAnUnambiguousReleaseAssetPath() {
        val repo = "owner/repo"
        val base = "https://github.com/$repo/releases/download/"
        assertTrue(DriverSources.isTrustedDownloadUrl(repo, base + "v1/Turnip%20Driver.zip"))
        assertTrue(DriverSources.isTrustedDownloadUrl(repo, base + "branch/v1/Driver%2Btest.zip"))
        for (path in listOf("v1", "/file.zip", "v1/../bad.zip", "v1/%2E./bad.zip", "v1/./bad.zip",
            "v1//bad.zip", "v1/bad%.zip", "v1/a b.zip", "v1/bad\\path", "v1/file.zip?token=1",
            "v1/file.zip#x", "v1/file\n.zip")) {
            assertFalse(DriverSources.isTrustedDownloadUrl(repo, base + path), path)
        }
        for (url in listOf(base.replace("https:", "http:"), base.replace("github.com", "user@github.com"),
            base.replace(repo, "another/repo"), base.replace("github.com", "github.com.example.org"))) {
            assertFalse(DriverSources.isTrustedDownloadUrl(repo, url + "v1/Driver.zip"))
        }
    }

    @Test
    fun normalizesGitHubRepositoryUrlsAndRejectsNonRepositoryPaths() {
        assertEquals("The412Banner/Banners-Turnip", DriverSources.normalize(" https://github.com/The412Banner/Banners-Turnip/releases/ "))
        assertEquals("OWNER/Repo", DriverSources.normalize("OWNER/Repo"))
        assertEquals("OWNER/Repo", DriverSources.normalize("HTTPS://GITHUB.COM/OWNER/Repo"))
        assertNull(DriverSources.normalize("https://example.com/owner/repo"))
        assertNull(DriverSources.normalize("https://github.com/owner/repo/issues"))
        assertNull(DriverSources.normalize("https://github.com/owner/repo?tab=releases"))
    }

    @Test
    fun addsAndRestoresDefaultsWithoutDuplicates() {
        val custom = "owner/repo"
        val withCustom = DriverSources.add(emptyList(), custom)
        val merged = DriverSources.addDefaults(withCustom + "the412banner/banners-turnip")

        assertEquals(5, merged.size)
        assertEquals(1, merged.count { it.equals("The412Banner/Banners-Turnip", ignoreCase = true) })
        assertTrue(merged.any { it.equals(custom, ignoreCase = true) })
    }

    @Test
    fun removesDefaultAndCustomSourcesByCanonicalIdentity() {
        val sources = DriverSources.defaults + "owner/repo"

        val removed = DriverSources.remove(sources, listOf("https://github.com/K11MCH1/AdrenoToolsDrivers/releases"))

        assertFalse(removed.any { it.equals("K11MCH1/AdrenoToolsDrivers", ignoreCase = true) })
        assertTrue(removed.contains("owner/repo"))
        val restored = DriverSources.addDefaults(removed)
        assertEquals(5, restored.size)
        assertTrue(DriverSources.defaults.all { default -> restored.any { it.equals(default, ignoreCase = true) } })
        assertTrue(restored.contains("owner/repo"))
    }

    @Test
    fun releaseParserShowsOnlyValidAndroidZipAssetsAndSkipsDrafts() {
        val json = """[
          {"id":1,"tag_name":"v1","name":"Release one","draft":false,"prerelease":false,"published_at":"2026-10-01T00:00:00Z","body":"notes","assets":[
            {"name":"Turnip.zip","size":123,"browser_download_url":"https://github.com/owner/repo/releases/download/v1/Turnip.zip"},
            {"name":"Turnip-Wayland.zip","size":123,"browser_download_url":"https://github.com/owner/repo/releases/download/v1/Turnip-Wayland.zip"},
            {"name":"wrong.zip","size":123,"browser_download_url":"https://example.com/wrong.zip"},
            {"name":"large.zip","size":536870913,"browser_download_url":"https://github.com/owner/repo/releases/download/v1/large.zip"}
          ]},
          {"id":3,"tag_name":"draft","draft":true,"assets":[]}
        ]"""

        val releases = DriverSources.parsePage("owner/repo", json, null, null).releases

        assertEquals(1, releases.size)
        assertEquals("v1", releases.single().tag)
        assertEquals(listOf("Turnip.zip"), releases.single().assets.map { it.name })
        assertEquals("v1", releases.single().assets.single().releaseTag)
    }

    @Test
    fun fetchReleasesUsesBoundedDirectRequestAndParsesPayload() = runTest {
        val json = """[
          {"id":2,"tag_name":"v2","name":"Release two","draft":false,"prerelease":false,"published_at":"2026-10-02T00:00:00Z","body":"notes","assets":[
            {"name":"Driver.zip","size":456,"browser_download_url":"https://github.com/owner/repo/releases/download/v2/Driver.zip"}
          ]}
        ]"""
        var requestedUrl = ""
        var requestedMaxBytes = 0L
        var requestedTimeout = 0L

        val releases = GitHubApi { url, maxBytes, timeoutMillis ->
            requestedUrl = url
            requestedMaxBytes = maxBytes
            requestedTimeout = timeoutMillis
            HttpTextResponse(200, json)
        }.releases("owner/repo", 1).releases

        assertEquals("https://api.github.com/repos/owner/repo/releases?per_page=50", requestedUrl)
        assertEquals(16L * 1024 * 1024, requestedMaxBytes)
        assertEquals(45_000L, requestedTimeout)
        assertEquals("v2", releases.single().tag)
        assertEquals(listOf("Driver.zip"), releases.single().assets.map { it.name })
    }

    @Test
    fun fetchReleasesSurfacesTransportAndHttpFailures() = runTest {
        assertFailsWith<IllegalStateException> {
            GitHubApi { _, _, _ ->
                HttpTextResponse(0, "", "Failed to fetch")
            }.releases("owner/repo", 1)
        }
        assertFailsWith<IllegalStateException> {
            GitHubApi { _, _, _ ->
                HttpTextResponse(403, """{"message":"API rate limit exceeded"}""")
            }.releases("owner/repo", 1)
        }
        assertFailsWith<IllegalStateException> {
            GitHubApi { _, _, _ ->
                HttpTextResponse(200, """{"message":"not an array"}""")
            }.releases("owner/repo", 1)
        }
    }
}
