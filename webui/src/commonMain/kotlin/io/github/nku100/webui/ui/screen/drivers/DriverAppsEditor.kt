package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.nku100.webui.app.AppSortConfig
import io.github.nku100.webui.ui.component.SearchPanelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal enum class DriverAppsSaveStatus { Idle, Saving, Saved, Failed }

internal class DriverAppsEditor(
    initialDraft: DriverAppsDraft,
    private val scope: CoroutineScope,
    private val persist: suspend (DriverAppsDraft) -> Boolean,
) {
    var draft by mutableStateOf(initialDraft)
        private set
    var saveStatus by mutableStateOf(DriverAppsSaveStatus.Idle)
        private set
    val saving: Boolean
        get() = saveStatus == DriverAppsSaveStatus.Saving || saveStatus == DriverAppsSaveStatus.Saved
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
        if (saving || !draft.hasChanges) return
        val snapshot = draft
        saveStatus = DriverAppsSaveStatus.Saving
        scope.launch {
            saveStatus = if (persist(snapshot)) DriverAppsSaveStatus.Saved else DriverAppsSaveStatus.Failed
        }
    }

    fun acknowledgeFailure() {
        if (saveStatus == DriverAppsSaveStatus.Failed) saveStatus = DriverAppsSaveStatus.Idle
    }
}
