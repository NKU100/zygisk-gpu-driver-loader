package io.github.nku100.webui.ui.screen.drivers

import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.data.PackageSettings
import kotlin.test.Test
import kotlin.test.assertEquals

class DriverSortingTest {
    private val older = DriverInfo(
        driverId = "driver-old",
        name = "891.14",
        libraryName = "vulkan.adr891.so",
        abi = "arm64-v8a",
        importedAtEpochMillis = 100,
    )
    private val middle = DriverInfo(
        driverId = "driver-mid",
        name = "Qualcomm Adreno 849",
        libraryName = "vulkan.ad07xx.so",
        abi = "arm64-v8a",
        importedAtEpochMillis = 200,
    )
    private val newer = DriverInfo(
        driverId = "driver-new",
        name = "886.6",
        libraryName = "vulkan.adr886.so",
        abi = "arm64-v8a",
        importedAtEpochMillis = 300,
    )
    private val drivers = listOf(older, newer, middle)

    @Test
    fun defaultSortShowsMostRecentlyImportedDriversFirst() {
        assertEquals(listOf(newer, middle, older), sortDrivers(drivers, emptyMap()))
    }

    @Test
    fun reverseFlagFlipsImportedOrder() {
        val config = DriverSortConfig(DriverSortType.IMPORTED_AT, reversed = true)

        assertEquals(listOf(older, middle, newer), sortDrivers(drivers, emptyMap(), config))
    }

    @Test
    fun nameSortUsesCaseInsensitiveOrderAndHonorsReverseFlag() {
        val config = DriverSortConfig(DriverSortType.NAME)

        assertEquals(listOf(newer, older, middle), sortDrivers(drivers, emptyMap(), config))
        assertEquals(
            listOf(middle, older, newer),
            sortDrivers(drivers, emptyMap(), config.toggleReversed()),
        )
    }

    @Test
    fun boundAppsSortUsesTheSumOfBothStatesAndHonorsReverseFlag() {
        val counts = mapOf(
            older.driverId to DriverAppCounts(enabled = 1, configured = 2),
            middle.driverId to DriverAppCounts(enabled = 2),
            newer.driverId to DriverAppCounts(configured = 1),
        )
        val config = DriverSortConfig(DriverSortType.BOUND_APPS)

        assertEquals(listOf(older, middle, newer), sortDrivers(drivers, counts, config))
        assertEquals(
            listOf(newer, middle, older),
            sortDrivers(drivers, counts, config.toggleReversed()),
        )
    }

    @Test
    fun boundAppsSortIgnoresRemovedAppsInBothDirections() {
        val config = ModuleConfig(
            targetPackages = listOf("gone.enabled"),
            packageSettings = mapOf(
                "installed" to PackageSettings(driverId = older.driverId),
                "gone.enabled" to PackageSettings(driverId = newer.driverId),
                "gone.configured" to PackageSettings(driverId = newer.driverId),
            ),
        )
        val counts = config.driverAppCounts(setOf("installed"))
        val sort = DriverSortConfig(DriverSortType.BOUND_APPS)

        assertEquals(listOf(older, newer, middle), sortDrivers(drivers, counts, sort))
        assertEquals(listOf(middle, newer, older), sortDrivers(drivers, counts, sort.toggleReversed()))
    }

    @Test
    fun equalBoundCountsFallBackToNewestImport() {
        val counts = mapOf(
            older.driverId to DriverAppCounts(enabled = 1),
            newer.driverId to DriverAppCounts(configured = 1),
        )

        assertEquals(
            listOf(newer, older, middle),
            sortDrivers(drivers, counts, DriverSortConfig(DriverSortType.BOUND_APPS)),
        )
    }
}
