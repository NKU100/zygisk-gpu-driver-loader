package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.nku100.webui.app.AppSortConfig
import io.github.nku100.webui.ui.component.SearchPanelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class DriverAppsEditor(
    initialDraft: DriverAppsDraft,
    private val scope: CoroutineScope,
    private val persist: suspend (DriverAppsDraft) -> DriverAppsSaveResult,
) {
    var draft by mutableStateOf(initialDraft)
        private set
    var saveResult by mutableStateOf<DriverAppsSaveResult?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    val searchPanel = SearchPanelState()
    var query by mutableStateOf("")
    var sortConfig by mutableStateOf(AppSortConfig())
    var showSystemApps by mutableStateOf(false)
    var onlyModified by mutableStateOf(false)
    var showExitConfirm by mutableStateOf(false)

    fun toggle(packageName: String) {
        if (saving) return
        draft = draft.toggle(packageName)
        if (!draft.hasChanges) onlyModified = false
    }

    fun discard() {
        if (saving) return
        draft = draft.reset()
        onlyModified = false
    }

    fun save() {
        if (saving || saveResult != null || !draft.hasChanges) return
        val snapshot = draft
        saving = true
        scope.launch {
            try {
                saveResult = persist(snapshot)
            } finally {
                saving = saveResult == DriverAppsSaveResult.Saved
            }
        }
    }

    fun dismissFailure() {
        if (!saving) saveResult = null
    }

    fun reviewChanges() {
        val conflict = saveResult as? DriverAppsSaveResult.Conflict ?: return
        draft = draft.reviewedAgainst(conflict.latest)
        onlyModified = draft.hasChanges
        saveResult = null
    }
}
