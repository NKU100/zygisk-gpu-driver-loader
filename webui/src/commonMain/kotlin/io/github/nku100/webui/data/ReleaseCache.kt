package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.platform.PlatformBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

@Serializable
internal data class RepositoryMetadata(
    @SerialName("count") val stars: Int,
    val checkedAt: Long = 0,
    // Older star-only caches have no description. An empty string means GitHub confirmed none.
    val description: String? = null,
)

internal data class CacheSnapshot(
    val history: ReleaseHistory = ReleaseHistory(),
    val metadata: RepositoryMetadata? = null,
    val revision: String = "",
    val metadataRevision: String = "",
)

internal class CacheConflict : IllegalStateException("Cache revision changed")

internal fun cacheToken(): String = Random.nextBytes(16).toHexString()

internal interface ReleaseStorage {
    suspend fun open(repo: String): CacheSnapshot
    suspend fun read(repo: String, part: ReleaseSlice): ReleasePage
    suspend fun publish(repo: String, old: CacheSnapshot, history: ReleaseHistory, part: ReleaseSlice, page: ReleasePage)
    suspend fun publishMetadata(repo: String, old: CacheSnapshot, metadata: RepositoryMetadata): String
    suspend fun remove(repo: String)
}

/**
 * A small index points into immutable pages. The first line of each index is its
 * revision. Both clients compare it under the same lock immediately before
 * rename, so a late fetch cannot overwrite a refresh or undo a removal.
 */
internal class ReleaseCache(
    private val root: String = ModuleInfo.CONFIG_PATH.substringBeforeLast('/') + "/cache/repositories",
    private val files: FileStore = PlatformFileStore,
    private val execute: RootCommand = PlatformBridge::exec,
) : ReleaseStorage {
    private fun directory(repo: String) =
        root + "/" + requireNotNull(DriverSources.identity(repo)).replace('/', '+')

    private fun quote(path: String) = "'" + path.replace("'", "'\\''") + "'"

    private suspend fun locked(body: String) {
        val result = execute("""
            (
              set -e
              umask 077
              mkdir -p ${quote(root)}
              {
                flock 9
                $body
              } 9>${quote("$root/.lock")}
            )
        """.trimIndent())
        if (result.errno == 73) throw CacheConflict()
        check(result.errno == 0) { result.stderr }
    }

    override suspend fun open(repo: String): CacheSnapshot {
        val dir = directory(repo)
        locked("""
            mkdir -p ${quote(dir)}
            cd ${quote(dir)}
            for index in versions stars; do
              if [ ! -f "${'$'}index" ] || ! read -r stamp < "${'$'}index" || [ "${'$'}{#stamp}" != 32 ]; then
                echo ${cacheToken()} > "${'$'}index"
              fi
            done
        """.trimIndent())
        val versions = files.read("$dir/versions")
        val metadata = files.read("$dir/stars")
        return withContext(Dispatchers.Default) {
            CacheSnapshot(
                history = runCatching {
                    Json.decodeFromString<ReleaseHistory>(versions.substringAfter('\n')).also { it.validate() }
                }.getOrDefault(ReleaseHistory()),
                metadata = runCatching {
                    Json.decodeFromString<RepositoryMetadata>(metadata.substringAfter('\n')).takeIf { it.stars >= 0 }
                }.getOrNull(),
                revision = versions.substringBefore('\n'),
                metadataRevision = metadata.substringBefore('\n'),
            )
        }
    }

    override suspend fun read(repo: String, part: ReleaseSlice): ReleasePage {
        require(token.matches(part.key))
        val text = files.read("${directory(repo)}/${part.key}")
        return withContext(Dispatchers.Default) {
            val data = Json.decodeFromString<ReleasePage>(text)
            require(data.ids.size <= 50 && data.ids.toSet().size == data.ids.size)
            val refs = part.refs.mapTo(mutableSetOf()) { it.id }
            require(data.slice(part.key, part.page, part.checkedAt).refs.filter { it.id in refs } == part.refs)
            val releaseIds = data.releases.map { it.id }
            require(releaseIds == data.ids.filter { it in releaseIds })
            val identity = DriverSources.identity(repo)
            for (release in data.releases) {
                require(release.repository.lowercase() == identity && release.tag.isNotBlank())
                require(release.assets.isNotEmpty() && release.assets.all {
                    it.repository == release.repository && it.releaseTag == release.tag &&
                        (it.sha256 == null || digest.matches(it.sha256)) &&
                        DriverSources.isUsableAsset(repo, it.name, it.sizeBytes, it.downloadUrl)
                })
            }
            data
        }
    }

    override suspend fun publish(
        repo: String,
        old: CacheSnapshot,
        history: ReleaseHistory,
        part: ReleaseSlice,
        page: ReleasePage,
    ) {
        val obsolete = old.history.parts.map { it.key } - history.parts.map { it.key }.toSet()
        val (index, payload) = withContext(Dispatchers.Default) {
            Json.encodeToString(history) to Json.encodeToString(page)
        }
        replace(repo, "versions", old.revision, part.key, index, payload, obsolete)
    }

    override suspend fun publishMetadata(repo: String, old: CacheSnapshot, metadata: RepositoryMetadata): String {
        val key = cacheToken()
        replace(repo, "stars", old.metadataRevision, key, Json.encodeToString(metadata))
        return key
    }

    private suspend fun replace(
        repo: String,
        name: String,
        revision: String,
        key: String,
        index: String,
        payload: String? = null,
        obsolete: List<String> = emptyList(),
    ) {
        require(token.matches(key) && obsolete.all { token.matches(it) })
        val dir = directory(repo)
        val stage = "$dir/$key"
        // Roll back a renamed page only under the lock and while the previous index
        // is still installed. A lost shell reply alone doesn't mean the rename failed.
        val publish = if (payload == null) "mv $key.idx.tmp $name" else """
            mv $key.page.tmp $key
            if ! mv $key.idx.tmp $name; then
                if read -r stamp < $name && [ "${'$'}stamp" = ${quote(revision)} ]; then
                    rm -f $key
                fi
                exit 1
            fi
        """.trimIndent()
        try {
            if (payload != null) files.write("$stage.page.tmp", payload)
            files.write("$stage.idx.tmp", "$key\n$index")
            locked("""
                cd ${quote(dir)} || exit 73
                read -r stamp < $name || exit 73
                [ "${'$'}stamp" = ${quote(revision)} ] || exit 73
                $publish
                ${if (obsolete.isEmpty()) "" else "rm -f " + obsolete.joinToString(" ") + " || :"}
            """.trimIndent())
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                runCatching { execute("rm -f ${quote("$stage.page.tmp")} ${quote("$stage.idx.tmp")}") }
            }
            throw error
        }
    }

    override suspend fun remove(repo: String) = locked("rm -rf ${quote(directory(repo))}")

    private fun ReleaseHistory.validate() {
        val keys = mutableSetOf<String>()
        val ids = mutableSetOf<Long>()
        var pending = false
        parts.forEachIndexed { index, part ->
            require(token.matches(part.key) && keys.add(part.key))
            require(part.refs.size <= 50 && part.refs.all { it.id > 0 && ids.add(it.id) })
            require(part.nextPage == null || part.nextPage == part.page + 1)
            require(index == 0 || parts[index - 1].nextPage != null)
            if (part.pending) {
                require(index > 0)
                pending = true
            } else {
                require(!pending && part.page == index + 1)
            }
        }
    }

    private companion object {
        val token = Regex("[0-9a-f]{32}")
        val digest = Regex("[0-9a-f]{64}")
    }
}
