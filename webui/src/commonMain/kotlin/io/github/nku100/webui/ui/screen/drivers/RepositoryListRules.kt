package io.github.nku100.webui.ui.screen.drivers

import io.github.nku100.webui.app.ReleaseState
import io.github.nku100.webui.data.DriverImportSourceKind
import io.github.nku100.webui.data.DriverSources

internal fun DriversUiState.repositoryImportCounts(): Map<String, Int> {
    if (listStatus == DriverListStatus.LOADING || listStatus == DriverListStatus.UNAVAILABLE) return emptyMap()
    val imported = mutableMapOf<String, MutableSet<String>>()
    for (driver in drivers) {
        if (driver.source.kind != DriverImportSourceKind.ONLINE_RELEASE) continue
        val key = DriverSources.identity(driver.source.repository) ?: continue
        imported.getOrPut(key) { mutableSetOf() }.add(driver.driverId)
    }
    return imported.mapValues { it.value.size }
}

internal enum class RepositoryRowStatus { LATEST, LOADING, FAILED, HISTORY, NO_DOWNLOADS, NO_RELEASES }

internal fun repositoryStarLabel(stars: Int?): String? {
    if (stars == null || stars <= 0) return null
    if (stars < 1_000) return stars.toString()
    val unit = if (stars < 1_000_000) 1_000 else 1_000_000
    val suffix = if (unit == 1_000) "k" else "M"
    val whole = stars / unit
    val decimal = stars % unit / (unit / 10)
    return if (whole >= 100 || decimal == 0) "$whole$suffix" else "$whole.$decimal$suffix"
}

internal fun missingDefaultRepositories(repositories: List<String>): List<String> {
    val existing = repositories.mapNotNull(DriverSources::identity).toSet()
    return DriverSources.defaults.filter { DriverSources.identity(it) !in existing }
}

internal fun visibleRepositoryNames(repositories: List<String>, visibleIndices: List<Int>): List<String> =
    visibleIndices.mapNotNull(repositories::getOrNull)

internal fun repositoryRowStatus(row: ReleaseState): RepositoryRowStatus = when {
    row.latest != null -> RepositoryRowStatus.LATEST
    row.failure != null && !row.hasRecords -> RepositoryRowStatus.FAILED
    row.hasMore -> RepositoryRowStatus.HISTORY
    row.loading -> RepositoryRowStatus.LOADING
    row.hasRecords -> RepositoryRowStatus.NO_DOWNLOADS
    else -> RepositoryRowStatus.NO_RELEASES
}
