package io.github.nku100.webui.ui.screen.drivers

import io.github.nku100.webui.data.DriverImportPhase
import io.github.nku100.webui.data.DriverImportProgress

internal val DriverImportProgress.fraction: Float?
    get() {
        if (phase == DriverImportPhase.DOWNLOADING) return null
        if (phase == DriverImportPhase.SAVING) return 1f
        val total = totalBytes?.takeIf { it > 0 } ?: return null
        return (completedBytes.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
    }

/** The system download stays indeterminate until the extraction indicator takes over. */
internal fun DriverImportProgress.targetBefore(next: DriverImportUiState): Float? = when {
    phase == DriverImportPhase.DOWNLOADING -> null
    phase != next.progress.phase || next.driver != null -> 1f
    else -> next.progress.fraction?.coerceAtLeast(fraction ?: 0f) ?: fraction
}

internal fun importSize(bytes: Long): String {
    if (bytes < 1_000L) return "$bytes B"
    val divisor = if (bytes < 1_000_000L) 1_000L else 1_000_000L
    val tenths = (bytes * 10 + divisor / 2) / divisor
    val whole = tenths / 10
    val number = if (tenths % 10 == 0L) whole.toString() else "$whole.${tenths % 10}"
    return if (divisor == 1_000L) "$number KB" else "$number MB"
}
