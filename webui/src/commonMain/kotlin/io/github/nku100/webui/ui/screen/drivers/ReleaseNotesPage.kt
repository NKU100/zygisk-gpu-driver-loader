package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.model.MarkdownState
import com.mikepenz.markdown.model.rememberMarkdownState
import io.github.nku100.webui.data.DriverRelease
import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.generated.resources.Res
import io.github.nku100.webui.generated.resources.back
import io.github.nku100.webui.generated.resources.document_details
import io.github.nku100.webui.generated.resources.driver_notes_empty
import io.github.nku100.webui.generated.resources.driver_notes_open_release
import io.github.nku100.webui.generated.resources.driver_notes_title
import io.github.nku100.webui.generated.resources.driver_release_prerelease
import io.github.nku100.webui.platform.openUrl
import io.github.nku100.webui.ui.document.MarkdownBlock
import io.github.nku100.webui.ui.document.MarkdownBlockSpacing
import io.github.nku100.webui.ui.document.MarkdownSectionBody
import io.github.nku100.webui.ui.document.MarkdownSectionRow
import io.github.nku100.webui.ui.util.rememberDefaultBlurBackdrop
import io.github.nku100.webui.ui.util.rememberGlassTopAppBarBandBrush
import io.github.nku100.webui.ui.util.topBarDefaultWindowInsetsPadding
import io.github.nku100.webui.ui.util.topBarInsetsPadding
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

@Composable
internal fun ReleaseNotesPage(
    release: DriverRelease,
    bottomPadding: Dp,
    onBack: () -> Unit,
    enableBlur: Boolean,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberDefaultBlurBackdrop(enableBlur)
    val document = remember(release.notes) { parseNotes(release.notes) }
    val expanded = remember(release.repository, release.tag) { mutableStateMapOf<Int, Boolean>() }
    // Keep the parser outside LazyColumn once a section has been opened, even while collapsed.
    val details = document.sections.mapIndexed { index, section ->
        key(index) { if (index in expanded) rememberMarkdownState(section.body) else null }
    }
    val releaseUrl = remember(release.repository, release.tag) {
        if (DriverSources.normalize(release.repository) == release.repository) {
            safeReleaseUrl("https://github.com/${release.repository}/releases/tag/${encodeReleasePathPart(release.tag)}")
        } else null
    }
    Scaffold(
        topBar = {
            GlassTopAppBar(
                title = stringResource(Res.string.driver_notes_title),
                contentModifier = Modifier.topBarInsetsPadding(),
                backdrop = backdrop,
                bandBrush = rememberGlassTopAppBarBandBrush(backdrop),
                progressiveBlur = enableBlur,
                scrollBehavior = scrollBehavior,
                defaultWindowInsetsPadding = topBarDefaultWindowInsetsPadding,
                navigationIcon = {
                    GlassIconButton(onClick = onBack) {
                        Icon(MiuixIcons.Symbol.ChevronBackward.toImageVector(), stringResource(Res.string.back), Modifier.size(28.dp), tint = colorScheme.onBackground)
                    }
                },
                actions = {
                    if (releaseUrl != null) GlassIconButton(onClick = { openUrl(releaseUrl) }) {
                        Icon(MiuixIcons.Symbol.Link.toImageVector(), stringResource(Res.string.driver_notes_open_release), Modifier.size(24.dp), tint = colorScheme.onBackground)
                    }
                },
            )
        },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection).then(backdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier),
            contentPadding = PaddingValues(start = 16.dp, top = insets.calculateTopPadding(), end = 16.dp, bottom = insets.calculateBottomPadding() + bottomPadding),
            verticalArrangement = Arrangement.spacedBy(MarkdownBlockSpacing),
        ) {
            item(key = "release") {
                Column(Modifier.padding(top = 10.dp)) {
                    Text(release.title.ifBlank { release.tag }, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(release.tag, Modifier.weight(1f, fill = false), fontSize = 13.sp, color = colorScheme.onSurfaceVariantSummary)
                        if (release.isPrerelease) Text(stringResource(Res.string.driver_release_prerelease), fontSize = 12.sp, color = colorScheme.primary)
                        Text(release.publishedAt.take(10), fontSize = 12.sp, color = colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
            if (document.blocks.isEmpty()) {
                item(key = "empty") { Text(stringResource(Res.string.driver_notes_empty), color = colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(vertical = 12.dp)) }
            } else {
                document.blocks.forEachIndexed { blockIndex, block ->
                    if (block.markdown != null) {
                        item(key = "notes-block-$blockIndex") { ReleaseMarkdown(block.markdown, release) }
                    } else {
                        val detailIndex = requireNotNull(block.detailIndex)
                        val section = document.sections[detailIndex]
                        item(key = "notes-detail-$detailIndex") {
                            Column {
                                NotesSectionRow(
                                    section.summary.ifBlank { stringResource(Res.string.document_details) },
                                    expanded[detailIndex] == true,
                                ) {
                                    expanded[detailIndex] = expanded[detailIndex] != true
                                }
                                if (expanded[detailIndex] == true) {
                                    MarkdownSectionBody {
                                        ReleaseMarkdown(section.body, release, details[detailIndex])
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseMarkdown(
    text: String,
    release: DriverRelease,
    cached: MarkdownState? = null,
) {
    val uriHandler = remember(release.repository, release.tag) {
        object : UriHandler {
            override fun openUri(uri: String) {
                val safeUrl = resolveReleaseNotesLink(uri, release.repository, release.tag) ?: return
                openUrl(safeUrl)
            }
        }
    }
    CompositionLocalProvider(LocalUriHandler provides uriHandler) {
        MarkdownBlock(text, cached ?: rememberMarkdownState(text), fallback = ::releaseNotesTextFallback)
    }
}

@Composable
private fun NotesSectionRow(summary: String, open: Boolean, onClick: () -> Unit) {
    val c = colorScheme
    val emphasized = Regex("\\*\\*(.+?)\\*\\*").find(summary)
    val title = emphasized?.groupValues?.get(1) ?: summary.substringBefore(':').ifBlank { summary }
    val detail = if (emphasized != null) summary.removeRange(emphasized.range).trim().trimStart(':', ' ') else summary.substringAfter(':', "").trim()
    val label = buildAnnotatedString {
        withStyle(SpanStyle(color = c.onSurface, fontWeight = FontWeight.SemiBold)) { append(title) }
        if (detail.isNotBlank()) withStyle(SpanStyle(color = c.onSurfaceVariantSummary)) { append(" $detail") }
    }
    MarkdownSectionRow(label, open, onClick)
}
