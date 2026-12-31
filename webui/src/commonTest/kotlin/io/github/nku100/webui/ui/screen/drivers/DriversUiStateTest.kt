package io.github.nku100.webui.ui.screen.drivers

import io.github.nku100.webui.data.DriverImportPhase
import io.github.nku100.webui.data.DriverImportProgress
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.data.PackageSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriversUiStateTest {
    private val dialog = DriverImportUiState("driver.zip", DriverImportProgress(DriverImportPhase.SAVING))

    private val installed = DriverInfo("driver-a", "Driver A", "libvulkan.so", "arm64-v8a")

    @Test
    fun badgeTracksOnlyInstalledDriversAndHidesUnreliableCounts() {
        val loading = DriversUiState(importDialog = dialog)
        assertNull(loading.installedDriverCount)
        assertNull(loading.afterListFailure().installedDriverCount)
        val fresh = loading.withVerifiedList(emptyList())
        assertEquals(0, fresh.installedDriverCount)
        val first = fresh.afterSuccessfulImport(installed)
        assertEquals(1, first.installedDriverCount)
        assertEquals(1, first.afterSuccessfulImport(installed).installedDriverCount)
        assertEquals(1, first.afterImportFailure(DriverArchiveError.CANCELLED).installedDriverCount)
        val second = first.afterSuccessfulImport(installed.copy(driverId = "driver-b"))
        assertEquals(2, second.installedDriverCount)
        assertNull(second.afterListFailure().installedDriverCount)
        val deleted = second.afterSuccessfulDelete("driver-b")
        assertEquals(1, deleted.installedDriverCount)
        assertEquals(0, deleted.afterSuccessfulDelete("driver-a").installedDriverCount)
    }

    @Test
    fun bindingChangesOnlyTheSelectedPackageDriver() {
        val original = ModuleConfig(
            targetPackages = listOf("app.one"),
            packageSettings = mapOf(
                "app.one" to PackageSettings(note = "keep"),
                "app.two" to PackageSettings(driverId = "other", note = "other note"),
            ),
        )

        val changed = original.withPackageDriver("app.one", "driver-a", listOf(installed))

        assertEquals("driver-a", changed?.packageSettings?.get("app.one")?.driverId)
        assertEquals("keep", changed?.packageSettings?.get("app.one")?.note)
        assertEquals(original.packageSettings["app.two"], changed?.packageSettings?.get("app.two"))
        assertEquals(original.targetPackages, changed?.targetPackages)
    }

    @Test
    fun systemDriverClearsBindingAndUnknownDriverIsRejected() {
        val config = ModuleConfig(packageSettings = mapOf("app.one" to PackageSettings(driverId = "driver-a", note = "keep")))

        assertEquals("", config.withPackageDriver("app.one", "", listOf(installed))?.packageSettings?.get("app.one")?.driverId)
        assertEquals("keep", config.withPackageDriver("app.one", "", listOf(installed))?.packageSettings?.get("app.one")?.note)
        assertNull(config.withPackageDriver("app.one", "missing", listOf(installed)))
    }

    @Test
    fun systemDriverRemovesOnlyTheSelectedEmptyProfileAndKeepsHookEnabled() {
        val config = ModuleConfig(
            targetPackages = listOf("app.one"),
            packageSettings = mapOf(
                "app.one" to PackageSettings(driverId = installed.driverId),
                "app.legacy" to PackageSettings(),
            ),
        )
        val expected = config.copy(packageSettings = mapOf("app.legacy" to PackageSettings()))
        assertEquals(expected, config.withPackageDriver("app.one", "", listOf(installed)))
        assertEquals(expected, expected.withPackageDriver("app.one", "", listOf(installed)))
    }

    @Test
    fun bindingCheckMatchesOnlyTheSelectedDriver() {
        val config = ModuleConfig(packageSettings = mapOf("app.one" to PackageSettings(driverId = "driver-a")))

        assertTrue(DriversUiState(drivers = listOf(installed)).isBound("driver-a", config))
        assertFalse(DriversUiState(drivers = listOf(installed)).isBound("other", config))
    }

    @Test
    fun driverAppCountsSeparateEnabledFromConfiguredWithoutCountingSystemDrivers() {
        val config = ModuleConfig(
            enabled = false,
            targetPackages = listOf("app.active", "app.active", "app.system"),
            packageSettings = mapOf(
                "app.active" to PackageSettings(driverId = "driver-a"),
                "app.inactive" to PackageSettings(driverId = "driver-a"),
                "app.other" to PackageSettings(driverId = "driver-b"),
                "app.system" to PackageSettings(note = "keep"),
            ),
        )

        assertEquals(
            mapOf(
                "driver-a" to DriverAppCounts(enabled = 1, configured = 1),
                "driver-b" to DriverAppCounts(enabled = 0, configured = 1),
            ),
            config.driverAppCounts(setOf("app.active", "app.inactive", "app.other", "app.system")),
        )
    }

    @Test
    fun enablingAnAppMovesItsCountWithoutChangingTheBoundDriver() {
        val config = ModuleConfig(
            packageSettings = mapOf("app.one" to PackageSettings(driverId = "driver-a")),
        )
        val enabled = config.copy(targetPackages = listOf("app.one"))

        val installedPackages = setOf("app.one")
        assertEquals(DriverAppCounts(enabled = 0, configured = 1), config.driverAppCounts(installedPackages)["driver-a"])
        assertEquals(DriverAppCounts(enabled = 1, configured = 0), enabled.driverAppCounts(installedPackages)["driver-a"])
    }

    @Test
    fun driverCountsFollowTheInstalledPackagesWithoutChangingSavedBindings() {
        val config = ModuleConfig(
            enabled = false,
            targetPackages = listOf("app.active", "app.removed"),
            packageSettings = mapOf(
                "app.active" to PackageSettings(driverId = "driver-a"),
                "app.removed" to PackageSettings(driverId = "driver-a"),
                "app.configured" to PackageSettings(driverId = "driver-a"),
                "app.missing" to PackageSettings(driverId = "driver-b", note = "keep"),
            ),
        )
        val installed = setOf("app.active", "app.configured")
        val reinstalled = installed + setOf("app.removed", "app.missing")

        assertTrue(config.driverAppCounts(emptySet()).isEmpty())
        assertEquals(mapOf("driver-a" to DriverAppCounts(enabled = 1, configured = 1)), config.driverAppCounts(installed))
        assertEquals(
            mapOf("driver-a" to DriverAppCounts(enabled = 2, configured = 1), "driver-b" to DriverAppCounts(configured = 1)),
            config.driverAppCounts(reinstalled),
        )
        assertTrue(DriversUiState().isBound("driver-b", config))
    }

    @Test
    fun uninstallDetectsBindingsEvenWithAllSwitchesOffAndNoInstalledApps() {
        val config = ModuleConfig(
            enabled = false,
            targetPackages = emptyList(),
            packageSettings = mapOf("app.removed" to PackageSettings(driverId = installed.driverId)),
        )

        assertTrue(DriversUiState(drivers = listOf(installed)).isBound(installed.driverId, config))
    }

    @Test
    fun repeatedImportKeepsSuccessFeedbackAfterListRefresh() {
        val state = DriversUiState(importDialog = dialog, drivers = listOf(installed), listStatus = DriverListStatus.FRESH)

        val result = state.afterSuccessfulImport(installed).withVerifiedList(listOf(installed))

        assertEquals(installed, result.importDialog?.driver)
        assertEquals(listOf(installed), result.drivers)
    }

    @Test
    fun failedImportClearsPreviousSuccessFeedback() {
        val state = DriversUiState(drivers = listOf(installed), importDialog = dialog.copy(driver = installed))

        val result = state.afterImportFailure(DriverArchiveError.INVALID_ZIP)

        assertNull(result.importDialog?.driver)
        assertEquals(DriverArchiveError.INVALID_ZIP, result.importDialog?.error)
    }

    @Test
    fun failedImportKeepsTheInstalledList() {
        val state = DriversUiState(importDialog = dialog, drivers = listOf(installed), isBusy = true)

        val afterFailure = state.afterImportFailure(DriverArchiveError.INVALID_ZIP)

        assertEquals(listOf(installed), afterFailure.drivers)
        assertEquals(DriverArchiveError.INVALID_ZIP, afterFailure.importDialog?.error)
    }

    @Test
    fun failedInitialListReadDoesNotClaimThereAreNoDriversAndCanRecover() {
        val failed = DriversUiState().afterListFailure()

        assertEquals(DriverListStatus.UNAVAILABLE, failed.listStatus)
        assertFalse(failed.showEmptyState)
        assertTrue(failed.canRetryList)

        val recovered = failed.withVerifiedList(emptyList())
        assertEquals(DriverListStatus.FRESH, recovered.listStatus)
        assertTrue(recovered.showEmptyState)
    }

    @Test
    fun importShowsTheDriverWithoutOfferingRetryWhileRefreshing() {
        val state = DriversUiState(importDialog = dialog, listStatus = DriverListStatus.FRESH, isBusy = true)

        val pending = state.afterSuccessfulImport(installed)

        assertEquals(listOf(installed), pending.drivers)
        assertEquals(installed, pending.importDialog?.driver)
        assertFalse(pending.canRetryList)
    }

    @Test
    fun deletingLastDriverWaitsForVerificationBeforeShowingEmptyState() {
        val state = DriversUiState(drivers = listOf(installed), listStatus = DriverListStatus.FRESH, isBusy = true)

        val pending = state.afterSuccessfulDelete(installed.driverId)

        assertTrue(pending.drivers.isEmpty())
        assertFalse(pending.canRetryList)
        assertFalse(pending.showEmptyState)
        assertTrue(pending.withVerifiedList(emptyList()).showEmptyState)
    }

    @Test
    fun successfulImportRemainsVisibleWhenFollowUpListReadFails() {
        val imported = DriverInfo("driver-b", "Driver B", "libb.so", "arm64-v8a", 1234, "abcdef")
        val state = DriversUiState(importDialog = dialog, drivers = listOf(installed), listStatus = DriverListStatus.FRESH)

        val afterRefreshFailure = state.afterSuccessfulImport(imported).afterListFailure()

        assertEquals(listOf(installed, imported), afterRefreshFailure.drivers)
        assertEquals(DriverListStatus.STALE, afterRefreshFailure.listStatus)
        assertEquals(imported, afterRefreshFailure.importDialog?.driver)
        assertNull(afterRefreshFailure.importDialog?.error)
        assertTrue(afterRefreshFailure.canRetryList)
    }

    @Test
    fun successfulDeletionRemainsVisibleWhenFollowUpListReadFails() {
        val state = DriversUiState(drivers = listOf(installed), listStatus = DriverListStatus.FRESH)

        val afterRefreshFailure = state.afterSuccessfulDelete("driver-a").afterListFailure()

        assertTrue(afterRefreshFailure.drivers.isEmpty())
        assertFalse(afterRefreshFailure.showEmptyState)
        assertEquals(DriverListStatus.STALE, afterRefreshFailure.listStatus)
        assertNull(afterRefreshFailure.deleteError)
        assertTrue(afterRefreshFailure.canRetryList)
    }
}
