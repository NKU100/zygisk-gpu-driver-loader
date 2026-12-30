package io.github.nku100.webui.data

import kotlinx.serialization.Serializable

/** Raw IDs include filtered releases so that filtering never moves a page boundary. */
@Serializable
internal data class ReleasePage(
    val ids: List<Long>,
    val releases: List<DriverRelease>,
    val nextPage: Int?,
) {
    fun slice(key: String, number: Int, now: Long): ReleaseSlice {
        val visible = releases.associateBy { it.id }
        return ReleaseSlice(key, number, nextPage, now, ids.map { id ->
            val release = visible[id]
            ReleaseRef(id, release?.title, release?.publishedAt.orEmpty())
        })
    }
}

@Serializable
internal data class ReleaseRef(val id: Long, val title: String?, val publishedAt: String)

@Serializable
internal data class ReleaseSlice(
    val key: String,
    val page: Int,
    val nextPage: Int?,
    val checkedAt: Long,
    val refs: List<ReleaseRef>,
    val pending: Boolean = false,
)

@Serializable
internal data class ReleaseHistory(val parts: List<ReleaseSlice> = emptyList()) {
    val latest: ReleaseRef?
        get() = parts.asSequence().flatMap { it.refs }.filter { it.title != null }.maxByOrNull { it.publishedAt }

    val nextPage: Int?
        get() = parts.lastOrNull { !it.pending }?.nextPage

    /** Splice in API order. A shifted suffix is usable offline but no longer certifies any page numbers. */
    fun merge(incoming: ReleaseSlice): ReleaseHistory {
        val prefix = parts.takeWhile { !it.pending && it.page < incoming.page }
        require(incoming.page == (prefix.lastOrNull()?.nextPage ?: 1))
        val prior = prefix.flatMapTo(mutableSetOf()) { part -> part.refs.map { it.id } }
        val current = incoming.copy(refs = incoming.refs.filterNot { it.id in prior })
        val verified = prefix + current
        if (current.nextPage == null || current.refs.isEmpty()) return ReleaseHistory(verified)

        val old = parts.drop(prefix.size)
        val ids = current.refs.map { it.id }
        if (old.firstOrNull()?.refs?.map { it.id } == ids) {
            return ReleaseHistory(verified + old.drop(1))
        }

        val cut = old.indexOfFirst { part -> part.refs.any { it.id == ids.last() } }
        if (cut < 0) return ReleaseHistory(verified)
        val oldIds = old.flatMap { part -> part.refs.map { it.id } }
        val common = oldIds.toSet().intersect(ids.toSet())
        if (oldIds.filter { it in common } != ids.filter { it in common }) return ReleaseHistory(verified)

        val tail = old.drop(cut).mapIndexedNotNull { index, part ->
            val remaining = if (index == 0) part.refs.dropWhile { it.id != ids.last() }.drop(1) else part.refs
            if (remaining.isEmpty()) null else part.copy(refs = remaining, pending = true)
        }
        return ReleaseHistory(verified + tail)
    }
}
