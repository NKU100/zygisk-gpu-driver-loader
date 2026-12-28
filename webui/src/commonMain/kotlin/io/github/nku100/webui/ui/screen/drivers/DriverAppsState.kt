package io.github.nku100.webui.ui.screen.drivers

import io.github.nku100.webui.app.AppSortConfig
import io.github.nku100.webui.app.sortPackages
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.data.PackageSettings
import io.github.nku100.webui.data.putOrRemoveDefault
import io.github.nku100.webui.data.withNormalizedTargetPackages
import io.github.nku100.webui.platform.PackageInfo

enum class DriverAppSelection {
    OFF,
    INDETERMINATE,
    ON,
}

data class DriverAppBaseline(
    val packageName: String,
    val driverId: String = "",
    val hookEnabled: Boolean = false,
    val hasNote: Boolean = false,
) {
    val hasProfile: Boolean
        get() = driverId.isNotEmpty() || hookEnabled || hasNote

    fun selection(currentDriverId: String): DriverAppSelection = when {
        driverId != currentDriverId -> DriverAppSelection.OFF
        hookEnabled -> DriverAppSelection.ON
        else -> DriverAppSelection.INDETERMINATE
    }
}

data class DriverAppsDraft(
    val driverId: String,
    val baselines: Map<String, DriverAppBaseline>,
    val selections: Map<String, DriverAppSelection> = emptyMap(),
) {
    val modifiedCount: Int
        get() = selections.count { (packageName, selection) ->
            selection != baselineSelection(packageName)
        }

    val hasChanges: Boolean
        get() = modifiedCount > 0

    fun baseline(packageName: String): DriverAppBaseline? = baselines[packageName]

    fun baselineSelection(packageName: String): DriverAppSelection =
        baselines[packageName]?.selection(driverId) ?: DriverAppSelection.OFF

    fun selectionFor(packageName: String): DriverAppSelection =
        if (packageName in baselines) {
            selections[packageName] ?: baselineSelection(packageName)
        } else {
            DriverAppSelection.OFF
        }

    fun isModified(packageName: String): Boolean =
        selectionFor(packageName) != baselineSelection(packageName) &&
            packageName in baselines

    fun toggle(packageName: String): DriverAppsDraft {
        if (packageName !in baselines) return this
        val baseline = baselineSelection(packageName)
        val next = nextDriverAppSelection(baseline, selectionFor(packageName))
        val updated = selections.toMutableMap()
        if (next == baseline) {
            updated.remove(packageName)
        } else {
            updated[packageName] = next
        }
        return copy(selections = updated)
    }

    fun reset(): DriverAppsDraft = copy(selections = emptyMap())

    fun applyTo(config: ModuleConfig): ModuleConfig {
        if (selections.isEmpty()) return config
        val normalized = config.withNormalizedTargetPackages()
        var targetPackages = normalized.targetPackages
        val settings = normalized.packageSettings.toMutableMap()
        for ((packageName, selection) in selections) {
            val base = baselines[packageName] ?: continue
            if (selection == base.selection(driverId)) continue
            val hookEnabled = selection == DriverAppSelection.ON
            targetPackages = if (hookEnabled) {
                if (packageName in targetPackages) targetPackages else targetPackages + packageName
            } else {
                targetPackages.filterNot { it == packageName }
            }
            val currentSettings = settings[packageName] ?: PackageSettings()
            val updatedSettings = when (selection) {
                DriverAppSelection.ON,
                DriverAppSelection.INDETERMINATE,
                -> currentSettings.copy(driverId = driverId)
                DriverAppSelection.OFF -> currentSettings.copy(driverId = "")
            }
            settings.putOrRemoveDefault(packageName, updatedSettings)
        }
        return normalized.copy(
            targetPackages = targetPackages,
            packageSettings = settings,
        )
    }

    companion object {
        fun create(
            driverId: String,
            packages: List<PackageInfo>,
            config: ModuleConfig,
        ): DriverAppsDraft {
            val targets = config.targetPackages.toSet()
            val baselines = packages.associate { pkg ->
                val settings = config.packageSettings[pkg.packageName]
                pkg.packageName to DriverAppBaseline(
                    packageName = pkg.packageName,
                    driverId = settings?.driverId.orEmpty(),
                    hookEnabled = pkg.packageName in targets,
                    hasNote = !settings?.note.isNullOrBlank(),
                )
            }
            return DriverAppsDraft(driverId = driverId, baselines = baselines)
        }
    }
}

fun nextDriverAppSelection(
    baseline: DriverAppSelection,
    current: DriverAppSelection,
): DriverAppSelection = when (baseline) {
    DriverAppSelection.OFF -> when (current) {
        DriverAppSelection.OFF -> DriverAppSelection.ON
        else -> DriverAppSelection.OFF
    }
    DriverAppSelection.ON -> when (current) {
        DriverAppSelection.ON -> DriverAppSelection.OFF
        else -> DriverAppSelection.ON
    }
    DriverAppSelection.INDETERMINATE -> when (current) {
        DriverAppSelection.INDETERMINATE -> DriverAppSelection.OFF
        DriverAppSelection.OFF -> DriverAppSelection.ON
        DriverAppSelection.ON -> DriverAppSelection.INDETERMINATE
    }
}

internal fun sortDriverApps(
    packages: List<PackageInfo>,
    draft: DriverAppsDraft,
    sortConfig: AppSortConfig = AppSortConfig(),
): List<PackageInfo> {
    val enabled = mutableSetOf<String>()
    val configured = mutableSetOf<String>()
    for ((packageName, baseline) in draft.baselines) {
        when (baseline.selection(draft.driverId)) {
            DriverAppSelection.ON -> enabled += packageName
            DriverAppSelection.INDETERMINATE -> configured += packageName
            DriverAppSelection.OFF -> Unit
        }
    }
    return sortPackages(packages, enabled, sortConfig, configured)
}

fun filterDriverApps(
    packages: List<PackageInfo>,
    draft: DriverAppsDraft,
    showSystemApps: Boolean = false,
    onlyModified: Boolean = false,
): List<PackageInfo> {
    return packages.filter { pkg ->
        val packageName = pkg.packageName
        val baseline = draft.baseline(packageName)
        val visibleSystem = showSystemApps ||
            !pkg.isSystemApp ||
            baseline?.hasProfile == true ||
            draft.isModified(packageName)
        val visibleModified = !onlyModified || draft.isModified(packageName)
        visibleSystem && visibleModified
    }
}

internal fun searchDriverApps(packages: List<PackageInfo>, query: String): List<PackageInfo> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isEmpty()) return packages
    return packages.filter { pkg ->
        pkg.label.contains(normalizedQuery, ignoreCase = true) ||
            pkg.packageName.contains(normalizedQuery, ignoreCase = true)
    }
}
