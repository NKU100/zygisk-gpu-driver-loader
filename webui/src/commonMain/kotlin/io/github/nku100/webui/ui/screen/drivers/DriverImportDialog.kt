package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nku100.webui.data.DriverImportPhase
import io.github.nku100.webui.data.DriverImportProgress
import io.github.nku100.webui.generated.resources.Res
import io.github.nku100.webui.generated.resources.driver_download_cancel
import io.github.nku100.webui.generated.resources.driver_download_close
import io.github.nku100.webui.generated.resources.driver_download_progress
import io.github.nku100.webui.generated.resources.driver_import_dialog_title
import io.github.nku100.webui.generated.resources.driver_import_failed
import io.github.nku100.webui.generated.resources.driver_import_phase_downloading
import io.github.nku100.webui.generated.resources.driver_import_phase_extracting
import io.github.nku100.webui.generated.resources.driver_import_phase_reading
import io.github.nku100.webui.generated.resources.driver_import_phase_saving
import io.github.nku100.webui.generated.resources.driver_import_success_title
import io.github.nku100.webui.generated.resources.ok
import io.github.nku100.webui.platform.isAndroidPlatform
import io.github.nku100.webui.platform.navigationBarBottomPadding
import io.github.nku100.webui.ui.component.OverlayBackHandler
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

@Composable
internal fun DriverImportDialog(
    state: DriverImportUiState?,
    actions: DriversActions,
    backdrop: LayerBackdrop?,
) {
    val latest by rememberUpdatedState(state)
    var retained by remember { mutableStateOf<DriverImportUiState?>(null) }
    if (state != null) SideEffect { retained = state }
    if (state == null && retained == null) return

    // Back and scrim taps must not cancel a transfer or acknowledge a result.
    OverlayBackHandler(enabled = state != null) {}
    GlassDialog(
        show = state != null,
        backdrop = backdrop,
        modifier = if (isAndroidPlatform) Modifier else Modifier.padding(bottom = navigationBarBottomPadding()),
        onDismissRequest = {},
        onDismissFinished = { if (latest == null) retained = null },
    ) {
        val dialog = latest ?: retained ?: return@GlassDialog
        DriverImportContent(
            state = dialog,
            onCancel = { if (latest?.canCancel == true) actions.onCancelDownload() },
            onDismiss = { if (latest?.isFinished == true) actions.onDismissImport() },
        )
    }
}

// One identity per phase. Byte ticks must not restart the fade or replace its outgoing content.
@Stable
private class ImportReadout(initial: DriverImportProgress) {
    var progress by mutableStateOf(initial)
    var fraction by mutableStateOf(initial.fraction)
}

@Composable
private fun DriverImportContent(
    state: DriverImportUiState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val latest by rememberUpdatedState(state)
    var readout by remember { mutableStateOf(ImportReadout(state.progress)) }
    var result by remember { mutableStateOf<DriverImportUiState?>(null) }
    val entrance = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        // Run alongside GlassDialog's entrance. A quick import never interrupts that spring.
        val entering = launch { entrance.animateTo(1f, folmeSpring(0.84f, 0.30f, 0.001f)) }
        // Coalesce byte ticks, but never cancel the fill animation of a visible phase.
        snapshotFlow { latest }.conflate().collect { next ->
            val previous = readout.progress
            val changing = previous.phase != next.progress.phase
            val target = previous.targetBefore(next)
            val from = readout.fraction ?: 0f
            if (!changing) readout.progress = next.progress
            if (target != null && target > from) {
                val duration = if (changing || next.isFinished) 108 else 75
                androidx.compose.animation.core.animate(from, target, animationSpec = tween(duration, easing = LinearEasing)) { value, _ ->
                    readout.fraction = value
                }
            } else {
                readout.fraction = target
            }
            if (changing || next.driver != null) withFrameNanos { }
            if (next.isFinished) {
                entering.join()
                result = next
            } else if (changing) {
                val current = latest
                if (current.driver != null && entering.isActive) {
                    entering.join()
                    result = current
                } else {
                    readout = ImportReadout(current.progress)
                }
            }
        }
    }

    AnimatedContent(
        targetState = result,
        modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = entrance.value.coerceIn(0f, 1f) },
        transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(140)) },
        label = "driver-import-result",
    ) { finished ->
        val failed = finished?.error
        val title = when {
            failed != null -> Res.string.driver_import_failed
            finished?.driver != null -> Res.string.driver_import_success_title
            else -> Res.string.driver_import_dialog_title
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = stringResource(title),
                fontSize = MiuixTheme.textStyles.title4.fontSize,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            val name = finished?.driver?.name ?: state.fileName
            Text(
                text = name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag(if (finished?.driver != null) "driver-import-driver-name" else "driver-import-file-name"),
            )
            if (finished == null) {
                Spacer(Modifier.height(16.dp))
                Crossfade(
                    targetState = readout,
                    animationSpec = tween(120, easing = LinearEasing),
                    label = "driver-import-stage",
                ) { ImportProgress(it) }
            } else if (failed != null) {
                Spacer(Modifier.height(8.dp))
                Text(importErrorText(failed), color = colorScheme.error, textAlign = TextAlign.Center)
            }
            if (finished != null || state.asset != null) {
                Spacer(Modifier.height(18.dp))
                GlassDialogButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = finished != null || state.canCancel,
                    role = if (finished != null) GlassDialogButtonRole.Primary else GlassDialogButtonRole.Normal,
                    onClick = if (finished != null) onDismiss else onCancel,
                ) {
                    val label = when {
                        failed != null -> Res.string.driver_download_close
                        finished != null -> Res.string.ok
                        else -> Res.string.driver_download_cancel
                    }
                    Text(stringResource(label))
                }
            }
        }
    }
}

@Composable
private fun ImportProgress(readout: ImportReadout) {
    val progress = readout.progress
    val fraction = readout.fraction
    Column(Modifier.fillMaxWidth()) {
        if (fraction == null) LinearProgressIndicator(height = 6.dp)
        else LinearProgressIndicator(progress = { fraction }, height = 6.dp)
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                phaseLabel(progress.phase),
                modifier = Modifier.weight(1f),
                fontSize = 13.sp,
                color = colorScheme.onSurfaceVariantSummary,
            )
            val total = progress.totalBytes
            val detail = when {
                fraction == null -> null
                progress.phase == DriverImportPhase.EXTRACTING -> "${(fraction * 100).toInt()}%"
                progress.phase == DriverImportPhase.SAVING || total == null || total <= 0 -> null
                else -> stringResource(
                    Res.string.driver_download_progress,
                    importSize((fraction * total).toLong().coerceAtMost(total)),
                    importSize(total),
                )
            }
            if (detail != null) Text(detail, fontSize = 13.sp, color = colorScheme.onSurfaceVariantSummary)
        }
    }
}

@Composable
private fun phaseLabel(phase: DriverImportPhase): String = stringResource(
    when (phase) {
        DriverImportPhase.READING -> Res.string.driver_import_phase_reading
        DriverImportPhase.DOWNLOADING -> Res.string.driver_import_phase_downloading
        DriverImportPhase.EXTRACTING -> Res.string.driver_import_phase_extracting
        DriverImportPhase.SAVING -> Res.string.driver_import_phase_saving
    },
)
