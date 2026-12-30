package io.github.nku100.webui.data

import io.github.nku100.webui.platform.HttpTextResponse
import io.github.nku100.webui.platform.PlatformBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class RateLimit(val until: Long, val known: Boolean, val quota: Boolean)

internal fun HttpTextResponse.rateLimit(now: Long, failures: Int = 0): RateLimit? {
    val quota = remaining == 0
    if (statusCode != 429 && (statusCode != 403 ||
            (!quota && retryAfter == null && !text.contains("rate limit", ignoreCase = true)))) return null
    val reset = resetSeconds?.takeIf { quota && it in 1..Long.MAX_VALUE / 1000 }
        ?.times(1000)?.takeIf { it > now }
    val retry = retryAfter?.takeIf { it in 1..(Long.MAX_VALUE - now) / 1000 }?.let { now + it * 1000 }
    val deadline = maxOf(reset ?: 0, retry ?: 0)
    val delay = 60_000L shl failures.coerceIn(0, 6)
    return RateLimit(if (deadline == 0L) now + delay else deadline, deadline != 0L, quota)
}

internal class GitHubFailure(val response: HttpTextResponse) :
    IllegalStateException(response.error ?: "GitHub returned HTTP ${response.statusCode}")

internal class GitHubApi(
    private val fetch: suspend (String, Long, Long) -> HttpTextResponse = PlatformBridge::fetchReleaseMetadata,
) {
    suspend fun releases(repository: String, page: Int): ReleasePage {
        val repo = requireNotNull(DriverSources.normalize(repository))
        require(page in 1 until Int.MAX_VALUE)
        val url = "https://api.github.com/repos/$repo/releases?per_page=50" + if (page > 1) "&page=$page" else ""
        val response = request(url, 16L * 1024 * 1024)
        return withContext(Dispatchers.Default) {
            val next = nextPage(response.link, repo, page)
            DriverSources.parsePage(repo, response.text, response.notes, next)
        }
    }

    suspend fun metadata(repository: String): RepositoryMetadata {
        val repo = requireNotNull(DriverSources.normalize(repository))
        val result = request("https://api.github.com/repos/$repo", 1024L * 1024)
        val fields = Json.parseToJsonElement(result.text).jsonObject
        val stars = fields.getValue("stargazers_count").jsonPrimitive.int
        check(stars >= 0)
        return RepositoryMetadata(
            stars = stars,
            description = fields["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
        )
    }

    private suspend fun request(url: String, maxBytes: Long): HttpTextResponse {
        val response = fetch(url, maxBytes, 45_000L)
        if (response.statusCode != 200 || response.error != null) throw GitHubFailure(response)
        return response
    }

    // GitHub may use /repositories/{numeric-id} in Link. Only consume the page number,
    // never follow a response-supplied URL or switch away from the configured repository.
    private fun nextPage(link: String?, repo: String, current: Int): Int? {
        val part = link?.split(',')?.firstOrNull { it.contains("rel=\"next\"") } ?: return null
        val url = part.substringAfter('<').substringBefore('>')
        val path = url.substringBefore('?')
        check(path.equals("https://api.github.com/repos/$repo/releases", ignoreCase = true) ||
            Regex("https://api[.]github[.]com/repositories/[0-9]+/releases").matches(path))
        val page = url.substringAfter('?', "").split('&').single { it.startsWith("page=") }
            .substringAfter('=').toInt()
        check(page == current + 1)
        return page
    }
}
