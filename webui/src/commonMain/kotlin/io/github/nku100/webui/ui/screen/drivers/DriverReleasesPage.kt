package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nku100.webui.app.CatalogProblem
import io.github.nku100.webui.app.ReleaseState
import io.github.nku100.webui.data.DriverRelease
import io.github.nku100.webui.data.DriverReleaseAsset
import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.generated.resources.Res
import io.github.nku100.webui.generated.resources.add
import io.github.nku100.webui.generated.resources.back
import io.github.nku100.webui.generated.resources.done
import io.github.nku100.webui.generated.resources.driver_download_install
import io.github.nku100.webui.generated.resources.driver_release_prerelease
import io.github.nku100.webui.generated.resources.loading
import io.github.nku100.webui.generated.resources.pull_to_refresh
import io.github.nku100.webui.generated.resources.refreshing
import io.github.nku100.webui.generated.resources.release_to_refresh
import io.github.nku100.webui.generated.resources.repo_download_count
import io.github.nku100.webui.generated.resources.repo_full_notes
import io.github.nku100.webui.generated.resources.repo_history_next
import io.github.nku100.webui.generated.resources.repo_history_retry
import io.github.nku100.webui.generated.resources.repo_list_no_downloads
import io.github.nku100.webui.generated.resources.repo_list_no_releases
import io.github.nku100.webui.generated.resources.repo_no_zips_hint
import io.github.nku100.webui.generated.resources.repo_open_link
import io.github.nku100.webui.generated.resources.repo_refresh_hint
import io.github.nku100.webui.platform.openUrl
import io.github.nku100.webui.ui.component.StatusTag
import io.github.nku100.webui.ui.util.rememberDefaultBlurBackdrop
import io.github.nku100.webui.ui.util.rememberGlassTopAppBarBandBrush
import io.github.nku100.webui.ui.util.topBarDefaultWindowInsetsPadding
import io.github.nku100.webui.ui.util.topBarInsetsPadding
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.FileDownloads
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorSchemeMode
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
internal fun DriverReleasesPage(
    repository: String,
    view: ReleaseState,
    drivers: DriversUiState,
    actions: DriversActions,
    problem: CatalogProblem?,
    onDismissProblem: () -> Unit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onMore: (manual: Boolean) -> Unit,
    onNotes: (DriverRelease) -> Unit,
    bottomPadding: Dp,
    enableBlur: Boolean,
) {
    val backdrop = rememberDefaultBlurBackdrop(enableBlur)
    val scrollBehavior = MiuixScrollBehavior()
    val list = rememberLazyListState()
    val pullState = rememberPullToRefreshState()
    val more by rememberUpdatedState(onMore)
    val items = view.items
    val hasItems = items.isNotEmpty()
    val limit = rememberFirstBatch(hasItems)
    val opacity = remember(hasItems) { Animatable(if (limit == Int.MAX_VALUE) 1f else 0f) }
    LaunchedEffect(hasItems) {
        if (hasItems) opacity.animateTo(1f, tween(160))
    }
    RestoreReleasePosition(list, items, view.scrollToTop)
    LaunchedEffect(view.nextAt, limit == Int.MAX_VALUE, drivers.importDialog != null) {
        if (limit != Int.MAX_VALUE || view.nextAt == null || drivers.importDialog != null) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .first { shouldLoadNext(view.nextAt, it) }
        more(false)
    }
    val canSeek = view.hasMore && view.nextAt == null &&
        !view.appending && !view.loading && !view.refreshing && view.appendFailure == null

    Scaffold(
        topBar = {
            GlassTopAppBar(
                title = repository.substringAfter('/'),
                contentModifier = Modifier.topBarInsetsPadding(),
                backdrop = backdrop,
                bandBrush = rememberGlassTopAppBarBandBrush(backdrop),
                progressiveBlur = enableBlur,
                scrollBehavior = scrollBehavior,
                defaultWindowInsetsPadding = topBarDefaultWindowInsetsPadding,
                navigationIcon = {
                    GlassIconButton(onClick = onBack) {
                        Icon(
                            MiuixIcons.Symbol.ChevronBackward.toImageVector(),
                            stringResource(Res.string.back), Modifier.size(28.dp), tint = colorScheme.onBackground,
                        )
                    }
                },
                actions = {
                    GlassIconButton(onClick = {
                        DriverSources.normalize(repository)?.let { openUrl("https://github.com/$it") }
                    }) {
                        Icon(
                            MiuixIcons.Symbol.Link.toImageVector(),
                            stringResource(Res.string.repo_open_link), Modifier.size(24.dp), tint = colorScheme.onBackground,
                        )
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal),
    ) { padding ->
        val direction = LocalLayoutDirection.current
        val top = padding.calculateTopPadding() + 6.dp
        PullToRefresh(
            modifier = Modifier
                .then(backdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier)
                .padding(start = padding.calculateStartPadding(direction), end = padding.calculateEndPadding(direction)),
            isRefreshing = view.refreshing,
            pullToRefreshState = pullState,
            onRefresh = onRefresh,
            refreshTexts = listOf(
                stringResource(Res.string.pull_to_refresh),
                stringResource(Res.string.release_to_refresh),
                stringResource(Res.string.refreshing),
                stringResource(Res.string.done),
            ),
            contentPadding = PaddingValues(top = top),
        ) {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize()
                    .then(if (canSeek) Modifier.seekOlder(list) { more(true) } else Modifier)
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .graphicsLayer { alpha = if (hasItems) opacity.value else 1f },
                contentPadding = PaddingValues(top = top, bottom = bottomPadding + 12.dp),
                overscrollEffect = null,
            ) {
                if (!hasItems) {
                    item(key = "empty") { ReleasePlaceholder(view, canSeek) }
                }
                items(
                    count = minOf(items.size, limit),
                    key = { items[it].id },
                    contentType = { "release" },
                ) { index ->
                    val release = items[index]
                    DriverReleaseCard(
                        release = release,
                        enabled = !drivers.isBusy && drivers.importDialog == null,
                        onNotes = { onNotes(release) },
                        onDownload = actions.onDownloadAsset,
                    )
                }
                if (hasItems && (view.appending || canSeek)) {
                    item(key = "history") {
                        Box(Modifier.fillMaxWidth().heightIn(min = 60.dp), contentAlignment = Alignment.Center) {
                            if (view.appending) {
                                InfiniteProgressIndicator(Modifier.size(24.dp))
                            } else {
                                Text(
                                    text = stringResource(Res.string.repo_history_next),
                                    color = colorScheme.onSurfaceVariantSummary,
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }
                }
                if (view.appendFailure != null && !view.appending) {
                    item(key = "retry") {
                        DriverTextActionButton(
                            text = stringResource(Res.string.repo_history_retry),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            enabled = !view.refreshing,
                            onClick = { more(true) },
                        )
                    }
                }
            }
        }
        DriverImportDialog(
            state = drivers.importDialog?.takeIf { it.asset != null },
            actions = actions,
            backdrop = backdrop,
        )
        CatalogProblemDialog(problem.takeIf { drivers.importDialog == null }, backdrop, onDismissProblem)
    }
}

@Composable
private fun rememberFirstBatch(hasItems: Boolean): Int {
    var filled by rememberSaveable { mutableStateOf(false) }
    var limit by remember { mutableIntStateOf(1) }
    LaunchedEffect(hasItems) {
        if (filled || !hasItems) return@LaunchedEffect
        for (count in 2..6) {
            withFrameNanos { }
            limit = count
        }
        withFrameNanos { }
        filled = true
        limit = Int.MAX_VALUE
    }
    return if (filled || !hasItems) Int.MAX_VALUE else limit
}

@Composable
private fun RestoreReleasePosition(list: LazyListState, items: List<DriverRelease>, refresh: Int) {
    val ids = remember(items) { items.map { it.id } }
    var previous by remember { mutableStateOf(ids) }
    var previousRefresh by rememberSaveable { mutableIntStateOf(refresh) }
    SideEffect {
        if (previousRefresh != refresh) {
            list.requestScrollToItem(0)
        } else if (previous != ids && previous.isNotEmpty()) {
            val first = list.firstVisibleItemIndex
            if (previous.getOrNull(first) != ids.getOrNull(first)) {
                releaseAnchor(previous, first, ids)?.let { list.requestScrollToItem(it, list.firstVisibleItemScrollOffset) }
            }
        }
        previous = ids
        previousRefresh = refresh
    }
}

private fun Modifier.seekOlder(list: LazyListState, onSeek: () -> Unit): Modifier = pointerInput(list) {
    val threshold = 48.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (list.canScrollForward) return@awaitEachGesture
        do {
            val event = awaitPointerEvent()
            val point = event.changes.firstOrNull { it.id == down.id } ?: break
            val offset = down.position - point.position
            if (offset.y > threshold && offset.y > kotlin.math.abs(offset.x)) {
                onSeek()
                break
            }
        } while (point.pressed)
    }
}

@Composable
private fun ReleasePlaceholder(view: ReleaseState, canSeek: Boolean) {
    val problem = view.failure ?: view.appendFailure
    when {
        view.loading || view.appending || view.nextAt == 0 -> {
            Box(Modifier.fillMaxWidth().heightIn(min = 260.dp), contentAlignment = Alignment.Center) {
                InfiniteProgressIndicator(Modifier.size(32.dp))
            }
        }
        problem != null -> {
            val text = problem.message(dialog = false)
            CatalogEmptyState(text.title, text.summary)
        }
        canSeek -> CatalogEmptyState(
            stringResource(Res.string.repo_list_no_downloads), stringResource(Res.string.repo_history_next),
        )
        view.hasRecords -> CatalogEmptyState(
            stringResource(Res.string.repo_list_no_downloads), stringResource(Res.string.repo_no_zips_hint),
        )
        else -> CatalogEmptyState(
            stringResource(Res.string.repo_list_no_releases), stringResource(Res.string.repo_refresh_hint),
        )
    }
}

@Composable
private fun DriverReleaseCard(
    release: DriverRelease,
    enabled: Boolean,
    onNotes: () -> Unit,
    onDownload: (DriverReleaseAsset) -> Unit,
) {
    val summary = remember(release.notes) { releaseSummaryResult(release.notes) }
    val secondary = colorScheme.onSurfaceVariantSummary
    val downloadBackground = colorScheme.secondaryContainer.copy(alpha = 0.8f)
    val downloadIconAlpha = when (colorSchemeMode) {
        ColorSchemeMode.Dark, ColorSchemeMode.MonetDark -> 0.7f
        else -> 0.9f
    }
    val downloadTint = colorScheme.onSurface.copy(alpha = downloadIconAlpha)
    val inset = Modifier.padding(horizontal = 16.dp)
    val hasSummary = summary.text.isNotBlank()
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),
        insideMargin = PaddingValues(vertical = 16.dp),
    ) {
        Row(inset.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                release.title, modifier = Modifier.weight(1f), fontSize = 16.sp, lineHeight = 21.sp,
                fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                release.publishedAt.substringBefore('T'),
                modifier = Modifier.padding(top = 2.dp), color = secondary, fontSize = 12.sp, maxLines = 1,
            )
        }
        Row(
            inset.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(release.tag, Modifier.weight(1f, fill = false), color = secondary, fontSize = 12.sp)
            if (release.isPrerelease) {
                StatusTag(
                    label = stringResource(Res.string.driver_release_prerelease),
                    backgroundColor = colorScheme.primary.copy(alpha = 0.12f),
                    contentColor = colorScheme.primary,
                    singleLine = true,
                )
            }
        }
        if (hasSummary) {
            ReleasePreview(
                summary,
                Modifier.fillMaxWidth().clickable(onClick = onNotes)
                    .then(inset).padding(top = 10.dp, bottom = 12.dp),
            )
        }
        HorizontalDivider(inset.padding(top = if (hasSummary) 0.dp else 12.dp, bottom = 4.dp))
        release.assets.forEach { file ->
            Row(
                inset.fillMaxWidth().padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(file.name, fontSize = 14.sp, lineHeight = 19.sp)
                    Text(
                        stringResource(Res.string.repo_download_count, driverBytes(file.sizeBytes), file.downloadCount),
                        modifier = Modifier.padding(top = 3.dp), color = secondary, fontSize = 12.sp,
                    )
                }
                IconButton(
                    enabled = enabled,
                    onClick = { onDownload(file) },
                    minWidth = 42.dp,
                    minHeight = 42.dp,
                    cornerRadius = 21.dp,
                    backgroundColor = downloadBackground,
                ) {
                    Icon(
                        MiuixIcons.Symbol.FileDownloads.toImageVector(),
                        contentDescription = stringResource(Res.string.driver_download_install),
                        modifier = Modifier.size(24.dp),
                        tint = downloadTint,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReleasePreview(summary: ReleaseSummaryResult, modifier: Modifier) {
    var overflow by remember(summary) { mutableStateOf(summary.isTruncated) }
    Column(modifier) {
        val fade = if (!overflow) Modifier else Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val brush = Brush.verticalGradient(
                    listOf(Color.Black, Color.Transparent),
                    startY = (size.height - 19.sp.toPx()).coerceAtLeast(0f),
                    endY = size.height,
                )
                onDrawWithContent {
                    drawContent()
                    drawRect(brush, blendMode = BlendMode.DstIn)
                }
            }
        Text(
            text = summary.text,
            modifier = Modifier.fillMaxWidth().then(fade),
            fontSize = 14.sp, lineHeight = 20.sp, maxLines = 3, overflow = TextOverflow.Clip,
            color = colorScheme.onSurfaceVariantSummary,
            onTextLayout = { overflow = summary.isTruncated || it.hasVisualOverflow },
        )
        Row(
            Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(stringResource(Res.string.repo_full_notes), fontSize = 13.sp, color = colorScheme.primary)
            Icon(MiuixIcons.Symbol.ChevronForward.toImageVector(), null, Modifier.size(11.dp), tint = colorScheme.primary)
        }
    }
}

private fun driverBytes(size: Long): String {
    if (size < 1024) return "$size B"
    val divisor = if (size < 1024 * 1024) 1024 else 1024 * 1024
    val tenths = (size * 10 + divisor / 2) / divisor
    val unit = if (divisor == 1024) "KB" else "MB"
    return "${tenths / 10}.${tenths % 10} $unit"
}
