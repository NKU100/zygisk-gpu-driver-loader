package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nku100.webui.app.CatalogProblem
import io.github.nku100.webui.generated.resources.Res
import io.github.nku100.webui.generated.resources.ok
import io.github.nku100.webui.generated.resources.repo_limit_empty
import io.github.nku100.webui.generated.resources.repo_limit_frequent
import io.github.nku100.webui.generated.resources.repo_limit_github
import io.github.nku100.webui.generated.resources.repo_limit_message
import io.github.nku100.webui.generated.resources.repo_limit_title
import io.github.nku100.webui.generated.resources.repo_limit_wait
import io.github.nku100.webui.generated.resources.repo_load_failed
import io.github.nku100.webui.generated.resources.repo_load_message
import io.github.nku100.webui.generated.resources.repo_load_retry
import io.github.nku100.webui.platform.PlatformBridge
import io.github.nku100.webui.platform.localTimestamp
import io.github.nku100.webui.ui.component.OverlayBackHandler
import io.github.nku100.webui.ui.util.dialogInsetsPadding
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

@Composable
internal fun CatalogEmptyState(title: String, summary: String) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp).padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Text(title, color = colorScheme.onSurfaceVariantSummary, fontSize = 16.sp, textAlign = TextAlign.Center)
        Text(summary, color = colorScheme.onSurfaceVariantSummary, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

internal data class ProblemText(val title: String, val summary: String)

@Composable
internal fun CatalogProblem.message(dialog: Boolean): ProblemText {
    val limit = limit ?: return ProblemText(
        stringResource(Res.string.repo_load_failed),
        stringResource(if (dialog) Res.string.repo_load_message else Res.string.repo_load_retry),
    )
    val title = when {
        limit.known && limit.quota -> if (dialog) Res.string.repo_limit_title else Res.string.repo_limit_empty
        dialog -> Res.string.repo_limit_github
        else -> Res.string.repo_limit_frequent
    }
    val summary = if (limit.known) {
        val current = localTimestamp(PlatformBridge.currentTimeMillis())
        val reset = localTimestamp(limit.until)
        val label = if (current.take(10) == reset.take(10)) reset.takeLast(8) else reset
        stringResource(Res.string.repo_limit_message, label)
    } else stringResource(Res.string.repo_limit_wait)
    return ProblemText(stringResource(title), summary)
}

@Composable
internal fun CatalogProblemDialog(problem: CatalogProblem?, backdrop: LayerBackdrop?, onDismiss: () -> Unit) {
    var last by remember { mutableStateOf<CatalogProblem?>(null) }
    if (problem != null) last = problem
    val content = last?.message(dialog = true) ?: return
    val message by rememberUpdatedState(content.summary)
    // WebUI resources initially return empty strings. The overlay can retain that first title.
    val show = problem != null && content.title.isNotBlank() && content.summary.isNotBlank()
    OverlayBackHandler(enabled = show, onBack = onDismiss)
    GlassDialog(
        show = show,
        backdrop = backdrop,
        title = content.title,
        modifier = Modifier.dialogInsetsPadding(),
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(message, Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            GlassDialogButton(
                modifier = Modifier.fillMaxWidth(),
                role = GlassDialogButtonRole.Primary,
                onClick = onDismiss,
            ) { Text(stringResource(Res.string.ok)) }
        }
    }
}
