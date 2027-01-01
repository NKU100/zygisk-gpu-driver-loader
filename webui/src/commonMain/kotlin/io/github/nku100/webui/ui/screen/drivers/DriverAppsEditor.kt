package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.nku100.webui.app.AppSortConfig
import io.github.nku100.webui.ui.component.SearchPanelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal enum class DriverAppsDialog { DISCARD_AND_EXIT, REVIEW }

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
    private var showExitConfirm by mutableStateOf(false)
    val dialog: DriverAppsDialog?
        get() = when {
            saveResult is DriverAppsSaveResult.Conflict -> DriverAppsDialog.REVIEW
            showExitConfirm -> DriverAppsDialog.DISCARD_AND_EXIT
            else -> null
        }
    private val canResolveDraft: Boolean
        get() = draft.hasChanges && !saving && saveResult == null && !showExitConfirm

    fun toggle(packageName: String) {
        if (saving || dialog != null) return
        draft = draft.toggle(packageName)
        if (!draft.hasChanges) onlyModified = false
    }

    fun discard() {
        if (!canResolveDraft) return
        draft = draft.reset()
        onlyModified = false
    }

    fun requestExitConfirmation() {
        if (canResolveDraft) showExitConfirm = true
    }

    fun dismissDialog() {
        showExitConfirm = false
        if (saveResult is DriverAppsSaveResult.Conflict) dismissFailure()
    }

    fun confirmDialog(onExit: () -> Unit) {
        when (dialog) {
            DriverAppsDialog.REVIEW -> reviewChanges()
            DriverAppsDialog.DISCARD_AND_EXIT -> {
                showExitConfirm = false
                onExit()
            }
            null -> Unit
        }
    }

    fun save() {
        if (!canResolveDraft) return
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

    private fun reviewChanges() {
        val conflict = saveResult as? DriverAppsSaveResult.Conflict ?: return
        draft = draft.reviewedAgainst(conflict.latest)
        onlyModified = draft.hasChanges
        saveResult = null
    }
}
