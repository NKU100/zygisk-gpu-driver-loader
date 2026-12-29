package io.github.nku100.webui.ui.screen.drivers

import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.app.CatalogProblem
import io.github.nku100.webui.app.ReleaseState
import io.github.nku100.webui.data.DriverImportSource
import io.github.nku100.webui.data.DriverImportSourceKind
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.ReleaseRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RepositoryListRulesTest {
    private fun testRelease() = ReleaseRef(1L, "Version 1", "2026-12-29")

    @Test
    fun missingDefaultsKeepConfiguredOrderAndIgnoreCase() {
        assertEquals(
            listOf("The412Banner/Banners-Turnip", "K11MCH1/AdrenoToolsDrivers"),
            missingDefaultRepositories(
                listOf("stevenmxz/adreno-tools-drivers", "faux123/turnip-faux123-driver"),
            ),
        )
        assertTrue(missingDefaultRepositories(DriverSources.defaults).isEmpty())
    }

    @Test
    fun visibleRepositoryNamesFollowLazyListIndices() {
        val names = listOf("One/First", "Two/Second", "Three/Third")
        assertEquals(listOf("One/First", "Three/Third"), visibleRepositoryNames(names, listOf(0, 2)))
        assertTrue(visibleRepositoryNames(names, emptyList()).isEmpty())
    }

    @Test
    fun rowStatusPrioritizesReleaseThenLoadingFailureAndHistory() {
        assertEquals(RepositoryRowStatus.LATEST, repositoryRowStatus(ReleaseState(latest = testRelease())))
        assertEquals(RepositoryRowStatus.NO_RELEASES, repositoryRowStatus(ReleaseState(loading = false)))
        assertEquals(RepositoryRowStatus.NO_DOWNLOADS, repositoryRowStatus(ReleaseState(hasRecords = true, loading = false)))
        assertEquals(RepositoryRowStatus.LOADING, repositoryRowStatus(ReleaseState(loading = true)))
        assertEquals(RepositoryRowStatus.FAILED, repositoryRowStatus(ReleaseState(failure = CatalogProblem())))
        assertEquals(RepositoryRowStatus.HISTORY, repositoryRowStatus(ReleaseState(hasMore = true)))
    }

    @Test
    fun countsOnlyDistinctOnlineImportsFromTheLastVerifiedList() {
        val source = DriverImportSource(DriverImportSourceKind.ONLINE_RELEASE, "Owner/Driver")
        val a = DriverInfo("a", "A", "liba.so", "arm64", source = source)
        val state = DriversUiState(drivers = listOf(
            a, a.copy(source = source.copy(repository = "owner/driver")),
            a.copy(driverId = "b", source = source.copy(kind = DriverImportSourceKind.LOCAL_ZIP)),
            a.copy(driverId = "c", source = DriverImportSource()),
        ))
        assertTrue(state.repositoryImportCounts().isEmpty())
        assertTrue(state.afterListFailure().repositoryImportCounts().isEmpty())
        val loaded = state.withVerifiedList(state.drivers)
        assertEquals(mapOf("owner/driver" to 1), loaded.repositoryImportCounts())
        assertEquals(loaded.repositoryImportCounts(), loaded.afterListFailure().repositoryImportCounts())
        assertEquals(2, loaded.afterSuccessfulImport(a.copy(driverId = "d")).repositoryImportCounts()["owner/driver"])
        assertTrue(loaded.afterSuccessfulDelete("a").repositoryImportCounts().isEmpty())
    }
}
