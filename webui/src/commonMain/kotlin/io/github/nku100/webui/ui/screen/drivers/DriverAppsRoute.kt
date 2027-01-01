package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.nku100.webui.app.AppsState
import io.github.nku100.webui.app.ModuleState
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.generated.resources.Res
import io.github.nku100.webui.generated.resources.back
import io.github.nku100.webui.generated.resources.cancel
import io.github.nku100.webui.generated.resources.driver_apps_config_load_failed
import io.github.nku100.webui.generated.resources.driver_apps_conflict_message
import io.github.nku100.webui.generated.resources.driver_apps_conflict_title
import io.github.nku100.webui.generated.resources.driver_apps_discard
import io.github.nku100.webui.generated.resources.driver_apps_driver_unavailable
import io.github.nku100.webui.generated.resources.driver_apps_retry
import io.github.nku100.webui.generated.resources.driver_apps_review
import io.github.nku100.webui.generated.resources.driver_apps_save_failed
import io.github.nku100.webui.generated.resources.driver_apps_unsaved_message
import io.github.nku100.webui.generated.resources.driver_apps_unsaved_title
import io.github.nku100.webui.generated.resources.loading
import io.github.nku100.webui.generated.resources.root_list_failed
import io.github.nku100.webui.platform.PlatformBridge
import io.github.nku100.webui.platform.navigationBarBottomPadding
import io.github.nku100.webui.ui.component.OverlayBackHandler
import io.github.nku100.webui.ui.component.SearchPanelPhase
import io.github.nku100.webui.ui.util.dialogInsetsPadding
import io.github.nku100.webui.ui.util.rememberDefaultBlurBackdrop
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole

@Composable
internal fun DriverAppsRoute(
    driver: DriverInfo,
    appsState: AppsState,
    moduleState: ModuleState,
    installedDrivers: List<DriverInfo>,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    saveScope: CoroutineScope,
    onSave: suspend (DriverAppsDraft) -> DriverAppsSaveResult,
) {
    if (!moduleState.configReady || !appsState.hasLoaded ||
        (appsState.packageListFailed && appsState.packages.isEmpty())
    ) {
        val loading = moduleState.isLoading || appsState.loading
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(
                    when {
                        loading -> Res.string.loading
                        !moduleState.configReady -> Res.string.driver_apps_config_load_failed
                        else -> Res.string.root_list_failed
                    },
                ),
                modifier = Modifier.padding(bottom = 16.dp),
            )
            if (!loading) {
                DriverTextActionButton(
                    text = stringResource(Res.string.driver_apps_retry),
                    modifier = Modifier.padding(bottom = 8.dp),
                    onClick = onRetry,
                )
            }
            DriverTextActionButton(text = stringResource(Res.string.back), onClick = onBack)
        }
        return
    }

    // Retain this visit across Activity recreation, but start from disk-backed state on re-entry.
    val editor = retain(driver.driverId) {
        DriverAppsEditor(
            DriverAppsDraft.create(driver.driverId, appsState.packages, moduleState.config),
            saveScope,
            onSave,
        )
    }
    val searchPanel = editor.searchPanel
    val searchOpen = searchPanel.phase == SearchPanelPhase.Expanding ||
        searchPanel.phase == SearchPanelPhase.Expanded
    val failureMessage = stringResource(Res.string.driver_apps_save_failed)
    val unavailableMessage = stringResource(Res.string.driver_apps_driver_unavailable)
    val result = editor.saveResult
    val blurBackdrop = rememberDefaultBlurBackdrop(moduleState.config.enableBlur)
    LaunchedEffect(result) {
        when (result) {
            DriverAppsSaveResult.Saved -> onBack()
            DriverAppsSaveResult.Failed, DriverAppsSaveResult.DriverUnavailable -> {
                PlatformBridge.toast(
                    if (result == DriverAppsSaveResult.DriverUnavailable) unavailableMessage else failureMessage,
                )
                editor.dismissFailure()
            }
            else -> Unit
        }
    }

    fun requestExit() {
        if (editor.saving) return
        if (editor.draft.hasChanges) {
            editor.requestExitConfirmation()
        } else {
            onBack()
        }
    }

    OverlayBackHandler(enabled = editor.saving || editor.dialog != null || searchOpen || editor.draft.hasChanges) {
        when {
            editor.saving -> Unit
            editor.dialog != null -> editor.dismissDialog()
            searchOpen -> searchPanel.collapse()
            else -> requestExit()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { _ ->
        Box(Modifier.fillMaxSize()) {
            DriverAppsPage(
                driver = driver,
                packages = appsState.packages,
                installedDrivers = installedDrivers,
                draft = editor.draft,
                query = editor.query,
                sortConfig = editor.sortConfig,
                showSystemApps = editor.showSystemApps,
                onlyModified = editor.onlyModified,
                saving = editor.saving,
                searchPanel = searchPanel,
                bottomPadding = navigationBarBottomPadding(),
                enableBlur = moduleState.config.enableBlur,
                blurBackdrop = blurBackdrop,
                onBack = ::requestExit,
                onQueryChange = { editor.query = it },
                onSortConfigChange = { editor.sortConfig = it },
                onToggleShowSystemApps = { editor.showSystemApps = !editor.showSystemApps },
                onToggleOnlyModified = { if (editor.draft.hasChanges) editor.onlyModified = !editor.onlyModified },
                onDiscardAll = editor::discard,
                onTogglePackage = editor::toggle,
                onSave = editor::save,
            )

            DriverAppsConfirmationDialog(
                dialog = editor.dialog,
                backdrop = blurBackdrop,
                onDismiss = editor::dismissDialog,
                onConfirm = { editor.confirmDialog(onBack) },
            )
        }
    }
}

@Composable
private fun DriverAppsConfirmationDialog(
    dialog: DriverAppsDialog?,
    backdrop: LayerBackdrop?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    var retained by remember { mutableStateOf<DriverAppsDialog?>(null) }
    if (dialog != null) SideEffect { retained = dialog }
    val mode = dialog ?: retained ?: return
    val review = mode == DriverAppsDialog.REVIEW
    val current by rememberUpdatedState(dialog)
    OverlayBackHandler(enabled = dialog != null, onBack = onDismiss)
    GlassDialog(
        show = dialog != null,
        backdrop = backdrop,
        modifier = Modifier.dialogInsetsPadding(),
        title = stringResource(
            if (review) Res.string.driver_apps_conflict_title else Res.string.driver_apps_unsaved_title,
        ),
        onDismissRequest = onDismiss,
        onDismissFinished = { if (current == null) retained = null },
    ) {
        Column {
            Text(
                text = stringResource(
                    if (review) Res.string.driver_apps_conflict_message else Res.string.driver_apps_unsaved_message,
                ),
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                GlassDialogButton(
                    modifier = Modifier.weight(1f)
                        .testTag(if (review) "driver-apps-review-cancel" else "driver-apps-discard-cancel"),
                    onClick = onDismiss,
                ) {
                    Text(stringResource(Res.string.cancel))
                }
                GlassDialogButton(
                    modifier = Modifier.weight(1f)
                        .testTag(if (review) "driver-apps-review" else "driver-apps-discard-confirm"),
                    role = GlassDialogButtonRole.Primary,
                    onClick = onConfirm,
                ) {
                    Text(stringResource(if (review) Res.string.driver_apps_review else Res.string.driver_apps_discard))
                }
            }
        }
    }
}
