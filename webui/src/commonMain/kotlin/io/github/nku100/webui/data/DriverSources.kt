package io.github.nku100.webui.data

import androidx.compose.runtime.Immutable
import io.github.nku100.webui.platform.HttpTextResponse
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.long
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Immutable
@Serializable
data class DriverReleaseAsset(
    val repository: String,
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val downloadCount: Int,
    val sha256: String? = null,
    val releaseTag: String = "",
)

@Immutable
@Serializable
data class DriverRelease(
    val id: Long,
    val repository: String,
    val tag: String,
    val title: String,
    val publishedAt: String,
    val notes: String,
    val isPrerelease: Boolean,
    val assets: List<DriverReleaseAsset>,
)

object DriverSources {
    const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true }

    val defaults = listOf(
        "StevenMXZ/Adreno-Tools-Drivers",
        "The412Banner/Banners-Turnip",
        "faux123/turnip-faux123-driver",
        "K11MCH1/AdrenoToolsDrivers",
    )

    fun normalize(value: String): String? {
        val input = value.trim().trimEnd('/')
        val path = when {
            input.startsWith("https://github.com/", ignoreCase = true) -> input.substring("https://github.com/".length)
            input.startsWith("http://", ignoreCase = true) || input.contains("://") -> return null
            else -> input
        }
        if ('?' in path || '#' in path || '\\' in path || '\u0000' in path) return null
        val segments = path.split('/')
        val repoSegments = when {
            segments.size == 2 -> segments
            segments.size == 3 && segments[2].equals("releases", ignoreCase = true) -> segments.take(2)
            else -> return null
        }
        val owner = repoSegments[0]
        val repo = repoSegments[1]
        if (!owner.matches(Regex("[A-Za-z0-9-]{1,39}")) ||
            !repo.matches(Regex("[A-Za-z0-9._-]{1,100}")) || repo == "." || repo == "..") return null
        return "$owner/$repo"
    }

    fun identity(repository: String): String? = normalize(repository)?.lowercase()

    fun effective(configured: List<String>?): List<String> = configured?.let(::deduplicate).orEmpty()
        .ifEmpty { if (configured == null) defaults else emptyList() }

    fun add(current: List<String>, value: String): List<String> {
        val repository = normalize(value) ?: return deduplicate(current)
        return deduplicate(current + repository)
    }

    fun addDefaults(current: List<String>, selected: List<String> = defaults): List<String> {
        val keys = selected.mapNotNull(::identity).toSet()
        return deduplicate(current + defaults.filter { identity(it) in keys })
    }

    fun remove(current: List<String>, selected: List<String>): List<String> {
        val keys = selected.mapNotNull(::identity).toSet()
        return deduplicate(current.filterNot { identity(it) in keys })
    }

    suspend fun fetchReleases(repository: String): List<DriverRelease> =
        GitHubApi().releases(repository, 1).releases

    internal suspend fun fetchReleases(
        repository: String,
        fetch: suspend (String, Long, Long) -> HttpTextResponse,
    ): List<DriverRelease> = GitHubApi(fetch).releases(repository, 1).releases

    internal fun parseReleases(repository: String, content: String): List<DriverRelease> =
        parsePage(repository, content, null, null).releases

    internal fun parsePage(
        repository: String,
        content: String,
        notes: List<String>?,
        nextPage: Int?,
    ): ReleasePage {
        val normalizedRepository = requireNotNull(normalize(repository))
        check(content.trimStart().startsWith("[")) { "Expected a GitHub release list" }
        val elements = json.parseToJsonElement(content).jsonArray
        check(elements.size <= 50 && (elements.isNotEmpty() || nextPage == null))
        check(notes == null || notes.size == elements.size)
        val ids = linkedSetOf<Long>()
        val releases = elements.mapIndexedNotNull { index, element ->
            val release = element.jsonObject
            val id = release.getValue("id").jsonPrimitive.long
            check(id > 0 && ids.add(id))
            val rawAssets = release.getValue("assets").jsonArray
            if (release["draft"]?.jsonPrimitive?.content == "true") return@mapIndexedNotNull null
            val tag = release["tag_name"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
                ?: return@mapIndexedNotNull null
            val assets = rawAssets.mapNotNull { assetElement ->
                val asset = assetElement.jsonObject
                val name = asset["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val size = asset["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: return@mapNotNull null
                val url = asset["browser_download_url"]?.jsonPrimitive?.content ?: return@mapNotNull null
                if (!isUsableAsset(normalizedRepository, name, size, url)) return@mapNotNull null
                val digest = asset["digest"]?.jsonPrimitive?.content
                    ?.removePrefix("sha256:")
                    ?.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }
                    ?.lowercase()
                DriverReleaseAsset(
                    repository = normalizedRepository,
                    name = name,
                    downloadUrl = url,
                    sizeBytes = size,
                    downloadCount = asset["download_count"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                    sha256 = digest,
                    releaseTag = tag,
                )
            }
            if (assets.isEmpty()) return@mapIndexedNotNull null
            DriverRelease(
                id = id,
                repository = normalizedRepository,
                tag = tag,
                title = release["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { tag } ?: tag,
                publishedAt = release["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                notes = notes?.get(index) ?: release["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                isPrerelease = release["prerelease"]?.jsonPrimitive?.content == "true",
                assets = assets,
            )
        }
        return ReleasePage(ids.toList(), releases, nextPage)
    }

    internal fun isUsableAsset(repository: String, name: String, size: Long, url: String): Boolean =
        size in 1..MAX_ARCHIVE_BYTES && isSupportedAssetName(name) && isDownloadUrl(repository, url)

    private fun isSupportedAssetName(name: String): Boolean =
        name.endsWith(".zip", ignoreCase = true) &&
            !name.endsWith("-wayland.zip", ignoreCase = true) &&
            !name.endsWith("-linux.zip", ignoreCase = true)

    fun isTrustedDownloadUrl(repository: String, url: String): Boolean =
        normalize(repository)?.let { isDownloadUrl(it, url) } == true

    private val releaseSegment = Regex("""[a-zA-Z0-9_~.!$&'()*+,;=:@%-]+""")
    private val malformedEscape = Regex("%(?![0-9a-fA-F]{2})")

    private fun isDownloadUrl(repository: String, url: String): Boolean {
        val prefix = "https://github.com/$repository/releases/download/"
        if (!url.startsWith("https://github.com/") || !url.startsWith(prefix, ignoreCase = true)) return false
        val segments = url.substring(prefix.length).split('/')
        return segments.size >= 2 && segments.all { segment ->
            val decodedDots = segment.replace("%2e", ".", ignoreCase = true)
            decodedDots != "." && decodedDots != ".." &&
                releaseSegment.matches(segment) && !malformedEscape.containsMatchIn(segment)
        }
    }

    private fun deduplicate(values: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        return values.mapNotNull { normalize(it) }.filter { seen.add(it.lowercase()) }
    }
}
