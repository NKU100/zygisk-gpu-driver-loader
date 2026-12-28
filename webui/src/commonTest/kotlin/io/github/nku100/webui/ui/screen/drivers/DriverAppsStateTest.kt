package io.github.nku100.webui.ui.screen.drivers

import io.github.nku100.webui.app.AppSortConfig
import io.github.nku100.webui.app.AppSortType
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.data.PackageSettings
import io.github.nku100.webui.platform.PackageInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriverAppsStateTest {
    private val currentDriver = "driver-current"
    private val otherDriver = "driver-other"
    private val packages = listOf(
        PackageInfo("com.example.off", "Off App"),
        PackageInfo("com.example.on", "On App"),
        PackageInfo("com.example.partial", "Partial App"),
        PackageInfo("com.example.system", "System App", isSystemApp = true),
    )

    private fun config() = ModuleConfig(
        targetPackages = listOf("com.example.on", "com.example.system"),
        packageSettings = mapOf(
            "com.example.on" to PackageSettings(driverId = currentDriver, note = "keep"),
            "com.example.partial" to PackageSettings(driverId = currentDriver),
            "com.example.system" to PackageSettings(driverId = currentDriver),
        ),
    )

    @Test
    fun savingFreezesEditsAndFailureAllowsRetryOfTheSameDraft() = runTest {
        val result = CompletableDeferred<Boolean>()
        val writes = mutableListOf<DriverAppsDraft>()
        val editor = DriverAppsEditor(DriverAppsDraft.create(currentDriver, packages, config()), this) {
            writes += it
            if (writes.size == 1) result.await() else true
        }
        editor.save()
        assertTrue(writes.isEmpty())
        editor.toggle("com.example.partial")
        editor.onlyModified = true
        val snapshot = editor.draft
        editor.save()
        editor.toggle("com.example.off")
        editor.discard()
        editor.save()
        yield()
        assertEquals(listOf(snapshot), writes)
        assertEquals(snapshot, editor.draft)
        assertTrue(editor.onlyModified)
        assertTrue(editor.saving)

        result.complete(false)
        yield()
        assertFalse(editor.saving)
        assertEquals(DriverAppsSaveStatus.Failed, editor.saveStatus)
        editor.acknowledgeFailure()
        assertEquals(DriverAppsSaveStatus.Idle, editor.saveStatus)
        assertEquals(snapshot, editor.draft)
        editor.toggle("com.example.off")
        assertEquals(2, editor.draft.modifiedCount)
        editor.toggle("com.example.off")
        editor.save()
        yield()
        assertEquals(listOf(snapshot, snapshot), writes)
        assertEquals(DriverAppsSaveStatus.Saved, editor.saveStatus)
        editor.save()
        yield()
        assertEquals(2, writes.size)
    }

    @Test
    fun clickTransitionsDependOnSavedBaselineState() {
        val draft = DriverAppsDraft.create(currentDriver, packages, config())

        assertEquals(DriverAppSelection.OFF, draft.selectionFor("com.example.off"))
        assertEquals(DriverAppSelection.ON, draft.selectionFor("com.example.on"))
        assertEquals(DriverAppSelection.INDETERMINATE, draft.selectionFor("com.example.partial"))

        val off = draft.toggle("com.example.off")
        assertEquals(DriverAppSelection.ON, off.selectionFor("com.example.off"))
        val offAgain = off.toggle("com.example.off")
        assertEquals(DriverAppSelection.OFF, offAgain.selectionFor("com.example.off"))
        assertEquals(0, offAgain.modifiedCount)

        val onOff = draft.toggle("com.example.on")
        assertEquals(DriverAppSelection.OFF, onOff.selectionFor("com.example.on"))
        assertEquals(DriverAppSelection.ON, onOff.toggle("com.example.on").selectionFor("com.example.on"))

        val partialOff = draft.toggle("com.example.partial")
        assertEquals(DriverAppSelection.OFF, partialOff.selectionFor("com.example.partial"))
        val partialOn = partialOff.toggle("com.example.partial")
        assertEquals(DriverAppSelection.ON, partialOn.selectionFor("com.example.partial"))
        val partialAgain = partialOn.toggle("com.example.partial")
        assertEquals(DriverAppSelection.INDETERMINATE, partialAgain.selectionFor("com.example.partial"))
        assertEquals(0, partialAgain.modifiedCount)
    }

    @Test
    fun applyToUpdatesBindingsTargetsAndCleansDefaultSettings() {
        val initial = config()
        val original = initial.copy(packageSettings = initial.packageSettings + ("com.example.legacy" to PackageSettings()))
        val draft = DriverAppsDraft.create(currentDriver, packages, original)
            .toggle("com.example.off")
            .toggle("com.example.on")
            .toggle("com.example.partial")

        val applied = draft.applyTo(original)

        assertTrue("com.example.off" in applied.targetPackages)
        assertEquals(currentDriver, applied.packageSettings.getValue("com.example.off").driverId)

        assertFalse("com.example.on" in applied.targetPackages)
        assertEquals("", applied.packageSettings.getValue("com.example.on").driverId)
        assertEquals("keep", applied.packageSettings.getValue("com.example.on").note)

        assertFalse("com.example.partial" in applied.targetPackages)
        assertNull(applied.packageSettings["com.example.partial"])
        assertEquals(PackageSettings(), applied.packageSettings["com.example.legacy"])
        assertEquals(draft.modifiedCount, 3)
    }

    @Test
    fun overridingOtherDriverIsDraftOnlyAndRestoresBaselineWhenReturnedToOff() {
        val original = ModuleConfig(
            targetPackages = listOf("com.example.off"),
            packageSettings = mapOf(
                "com.example.off" to PackageSettings(driverId = otherDriver, note = "keep"),
            ),
        )
        val draft = DriverAppsDraft.create(currentDriver, packages, original)
        val overridden = draft.toggle("com.example.off")

        assertEquals(DriverAppSelection.ON, overridden.selectionFor("com.example.off"))
        val applied = overridden.applyTo(original)
        assertEquals(currentDriver, applied.packageSettings.getValue("com.example.off").driverId)
        assertTrue("com.example.off" in applied.targetPackages)

        val restored = overridden.toggle("com.example.off")
        assertEquals(0, restored.modifiedCount)
        assertEquals(original, restored.applyTo(original))
    }

    @Test
    fun filteringHidesOrdinarySystemAppsAndSupportsModifiedAndQuery() {
        val plainPackages = packages + PackageInfo("com.example.plain.system", "Plain System", isSystemApp = true)
        val draft = DriverAppsDraft.create(currentDriver, plainPackages, config())
        assertTrue(filterDriverApps(packages, draft).any { it.packageName == "com.example.system" })

        val visibleDefault = filterDriverApps(plainPackages, draft)
        assertFalse(visibleDefault.any { it.packageName == "com.example.plain.system" })
        assertTrue(
            filterDriverApps(plainPackages, draft, showSystemApps = true)
                .any { it.packageName == "com.example.plain.system" },
        )

        val modified = draft.toggle("com.example.plain.system")
        assertTrue(
            filterDriverApps(plainPackages, modified)
                .any { it.packageName == "com.example.plain.system" },
        )
        assertEquals(
            listOf("com.example.plain.system"),
            filterDriverApps(plainPackages, modified, onlyModified = true).map { it.packageName },
        )
        assertEquals(
            listOf("com.example.off"),
            searchDriverApps(visibleDefault, "off app").map { it.packageName },
        )
        assertEquals(
            listOf("com.example.partial"),
            searchDriverApps(visibleDefault, "com.example.part").map { it.packageName },
        )
    }

    @Test
    fun sortAndReverseApplyWithinSavedCurrentDriverGroups() {
        val apps = listOf(
            PackageInfo("com.a", "Zulu"),
            PackageInfo("com.b", "Echo"),
            PackageInfo("com.c", "Alpha"),
            PackageInfo("com.d", "Charlie"),
            PackageInfo("com.e", "Bravo"),
            PackageInfo("com.f", "Delta"),
        )
        val config = ModuleConfig(
            targetPackages = listOf("com.a", "com.b", "com.e"),
            packageSettings = mapOf(
                "com.a" to PackageSettings(driverId = currentDriver),
                "com.b" to PackageSettings(driverId = currentDriver),
                "com.c" to PackageSettings(driverId = currentDriver),
                "com.d" to PackageSettings(driverId = currentDriver),
                "com.e" to PackageSettings(driverId = otherDriver),
            ),
        )
        val draft = DriverAppsDraft.create(currentDriver, apps, config)
        fun labels(type: AppSortType, reversed: Boolean) =
            sortDriverApps(apps, draft, AppSortConfig(type, reversed)).map { it.label }

        assertEquals(listOf("Echo", "Zulu", "Alpha", "Charlie", "Bravo", "Delta"), labels(AppSortType.NAME, false))
        assertEquals(listOf("Zulu", "Echo", "Charlie", "Alpha", "Delta", "Bravo"), labels(AppSortType.NAME, true))
        assertEquals(listOf("Zulu", "Echo", "Alpha", "Charlie", "Bravo", "Delta"), labels(AppSortType.PACKAGE_NAME, false))
        assertEquals(listOf("Echo", "Zulu", "Charlie", "Alpha", "Delta", "Bravo"), labels(AppSortType.PACKAGE_NAME, true))
    }

    @Test
    fun togglesKeepOrderInListsAndSearchUntilReopenedAfterSave() {
        val original = config()
        val draft = DriverAppsDraft.create(currentDriver, packages, original)
        val edited = draft.toggle("com.example.on").toggle("com.example.off")
        val order = listOf("On App", "System App", "Partial App", "Off App")
        assertEquals(order, sortDriverApps(packages, draft).map { it.label })
        val visible = filterDriverApps(sortDriverApps(packages, edited), edited)
        assertEquals(order, visible.map { it.label })
        assertEquals(order, searchDriverApps(visible, "app").map { it.label })
        assertEquals(
            listOf("On App", "Off App"),
            filterDriverApps(visible, edited, onlyModified = true).map { it.label },
        )

        val reopened = DriverAppsDraft.create(currentDriver, packages, edited.applyTo(original))
        assertEquals(
            listOf("Off App", "System App", "Partial App", "On App"),
            sortDriverApps(packages, reopened).map { it.label },
        )
    }
}
