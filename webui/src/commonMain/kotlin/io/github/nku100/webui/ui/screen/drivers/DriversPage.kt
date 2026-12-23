package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.animation.CapturedAnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverPathEntry
import io.github.nku100.webui.data.DriverRelease
import io.github.nku100.webui.data.DriverReleaseAsset
import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.platform.PackageInfo
import io.github.nku100.webui.ui.component.OverlayBackHandler
import io.github.nku100.webui.ui.util.rememberDefaultBlurBackdrop
import io.github.nku100.webui.ui.util.rememberGlassTopAppBarBandBrush
import io.github.nku100.webui.ui.util.topBarDefaultWindowInsetsPadding
import io.github.nku100.webui.ui.util.topBarInsetsPadding
import kotlin.time.Instant
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import io.github.nku100.webui.generated.resources.*
import kotlin.math.roundToInt

@Composable
fun DriversPage(
    state: DriversUiState,
    config: ModuleConfig,
    packages: List<PackageInfo> = emptyList(),
    onBack: () -> Unit,
    onOpenZipPicker: () -> Unit,
    onBrowseZipDirectory: (String) -> Unit,
    onSelectZip: (DriverPathEntry) -> Unit,
    onRetryZipDirectory: () -> Unit,
    onCancelZipPicker: () -> Unit,
    onImportSelectedZip: () -> Unit,
    onDelete: (String, Boolean) -> Unit,
    onRetryList: () -> Unit,
    onAddRepository: suspend (String) -> Boolean,
    onAddDefaultRepositories: suspend () -> Boolean,
    onRemoveRepository: suspend (String) -> Boolean,
    onClearSourceError: () -> Unit,
    onToggleRepository: (String) -> Unit,
    onRetryRepository: (String) -> Unit,
    onDownloadAsset: (DriverReleaseAsset) -> Unit,
    onCancelDownload: () -> Unit,
    onDismissDownload: () -> Unit,
    bottomPadding: Dp,
    enableBlur: Boolean,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val blurBackdrop = rememberDefaultBlurBackdrop(enableBlur)
    var selectedDriverId by remember { mutableStateOf<String?>(null) }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    var showDefaultRepositoriesDialog by remember { mutableStateOf(false) }
    var showAddRepositoryDialog by remember { mutableStateOf(false) }
    var addRepositoryInput by remember { mutableStateOf("") }
    var confirmDeleteRepository by remember { mutableStateOf<String?>(null) }
    var sourceActionBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val selectedDriver = state.drivers.firstOrNull { it.driverId == selectedDriverId }
    val pendingDelete = state.drivers.firstOrNull { it.driverId == confirmDeleteId }
    val expandedRepositoryKey = state.expandedRepository?.let(DriverSources::identity)
    val releaseHeights = remember { mutableStateMapOf<String, Int>() }
    val releaseNotesExpanded = remember { mutableStateMapOf<String, Boolean>() }
    val releaseNotesOverflow = remember { mutableStateMapOf<String, Boolean>() }
    val repositoryPresentations = rememberRepositoryPresentations(
        repositories = state.repositories,
        expandedRepositoryKey = expandedRepositoryKey,
        repositoryReleases = state.repositoryReleases,
        releaseHeights = releaseHeights,
        releaseNotesExpanded = releaseNotesExpanded,
    )

    Scaffold(
        topBar = {
            GlassTopAppBar(
                title = stringResource(Res.string.drivers_title),
                contentModifier = Modifier.topBarInsetsPadding(),
                backdrop = blurBackdrop,
                bandBrush = rememberGlassTopAppBarBandBrush(blurBackdrop),
                progressiveBlur = enableBlur,
                scrollBehavior = scrollBehavior,
                defaultWindowInsetsPadding = topBarDefaultWindowInsetsPadding,
                navigationIcon = {
                    GlassIconButton(onClick = onBack) {
                        Icon(
                            imageVector = MiuixIcons.Symbol.ChevronBackward.toImageVector(),
                            modifier = Modifier.size(28.dp),
                            tint = colorScheme.onSurface,
                            contentDescription = stringResource(Res.string.back),
                        )
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxHeight()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .then(blurBackdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier),
                contentPadding = innerPadding,
                overscrollEffect = null,
            ) {
                item { SmallTitle(text = stringResource(Res.string.driver_online_repositories)) }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DriverTextActionButton(
                            text = stringResource(Res.string.driver_add_default_repositories),
                            modifier = Modifier.weight(1f),
                            enabled = !sourceActionBusy && !state.isBusy,
                            onClick = { showDefaultRepositoriesDialog = true; onClearSourceError() },
                        )
                        DriverPrimaryButton(
                            text = stringResource(Res.string.driver_add_repository),
                            modifier = Modifier.weight(1f),
                            enabled = !sourceActionBusy && !state.isBusy,
                            onClick = { addRepositoryInput = ""; showAddRepositoryDialog = true; onClearSourceError() },
                        )
                    }
                }
                state.sourceActionError?.let { error ->
                    item {
                        Text(
                            sourceActionErrorText(error),
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                            color = colorScheme.error,
                        )
                    }
                }
                state.repositories.forEachIndexed { repositoryIndex, repository ->
                    val repositoryKey = DriverSources.identity(repository) ?: repository.lowercase()
                    val presentation = repositoryPresentations[repositoryKey]
                    val isExpanded = expandedRepositoryKey == repositoryKey
                    val releaseState = state.repositoryReleases[repositoryKey]
                    val releaseContent = releaseState?.takeIf { it.isLoading || it.hasError || it.hasLoaded }
                    val isLastRepository = repositoryIndex == state.repositories.lastIndex
                    val lazyPresentation = presentation?.takeIf {
                        it.useLazyContent && it.contentActive && releaseContent != null
                    }
                    val lazyLayout = lazyPresentation?.let { active ->
                        if (active.idle) {
                            val heights = active.liveHeights
                            VisibleReleaseLayout(
                                items = visibleReleaseItems(heights, heights.sum()),
                                alpha = 1f,
                            )
                        } else {
                            val heights = active.animationHeights
                            val totalHeight = heights.sum()
                            val visibleHeight = (active.heightFraction * totalHeight)
                                .roundToInt()
                                .coerceIn(0, totalHeight)
                            VisibleReleaseLayout(
                                items = visibleReleaseItems(heights, visibleHeight),
                                alpha = active.contentAlpha.coerceIn(0f, 1f),
                            )
                        }
                    }
                    val contentActive = presentation?.contentActive == true
                    val hasVisibleContent = when {
                        lazyPresentation != null -> lazyLayout?.items?.isNotEmpty() == true
                        else -> contentActive && releaseContent != null
                    }
                    item(key = "driver-repository-$repositoryKey") {
                        Box(
                            modifier = Modifier.driverGroupSegment(
                                isFirst = repositoryIndex == 0,
                                isLast = isLastRepository && !hasVisibleContent,
                            ),
                        ) {
                            RepositorySourceItem(
                                repository = repository,
                                releaseState = releaseState,
                                isExpanded = isExpanded,
                                isEnabled = !state.isBusy && !sourceActionBusy,
                                onToggle = { onToggleRepository(repository) },
                                onDelete = { confirmDeleteRepository = repository; onClearSourceError() },
                            )
                        }
                    }
                    if (lazyPresentation != null) {
                        val releases = releaseContent?.releases.orEmpty()
                        lazyLayout?.items?.forEach { visible ->
                            val release = releases.getOrNull(visible.index) ?: return@forEach
                            val releaseKey = lazyPresentation.releaseKeys.getOrNull(visible.index) ?: return@forEach
                            val clipped = visible.visibleHeight < visible.fullHeight
                            val alpha = lazyLayout.alpha
                            val isLastVisible = visible.index == lazyLayout.items.last().index
                            item(key = "driver-release-$releaseKey") {
                                Box(
                                    modifier = Modifier
                                        .driverGroupSegment(
                                            isFirst = false,
                                            isLast = isLastRepository && isLastVisible,
                                        )
                                        .then(
                                            if (clipped) Modifier.clipToHeight(visible.visibleHeight)
                                            else Modifier,
                                        ),
                                ) {
                                    Box(
                                        modifier = if (alpha < 0.999f) {
                                            Modifier.graphicsLayer { this.alpha = alpha }
                                        } else {
                                            Modifier
                                        },
                                    ) {
                                        DriverReleaseItem(
                                            release = release,
                                            enabled = !state.isBusy && isExpanded,
                                            notesExpanded = releaseNotesExpanded[releaseKey] ?: false,
                                            notesOverflow = releaseNotesOverflow[releaseKey] ?: false,
                                            onNotesExpandedChange = { releaseNotesExpanded[releaseKey] = it },
                                            onNotesOverflowChange = { releaseNotesOverflow[releaseKey] = it },
                                            onDownload = onDownloadAsset,
                                            modifier = Modifier.onSizeChanged {
                                                if (releaseHeights[releaseKey] != it.height) {
                                                    releaseHeights[releaseKey] = it.height
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        item(key = "driver-repository-content-$repositoryKey") {
                            Box(
                                modifier = Modifier.driverGroupSegment(
                                    isFirst = false,
                                    isLast = isLastRepository,
                                ),
                            ) {
                                CapturedAnimatedVisibility(
                                    visible = isExpanded,
                                    enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                                    exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
                                ) {
                                    DriverRepositoryReleaseList(
                                        releaseState = releaseState,
                                        repositoryKey = repositoryKey,
                                        enabled = !state.isBusy,
                                        releaseHeights = releaseHeights,
                                        releaseNotesExpanded = releaseNotesExpanded,
                                        releaseNotesOverflow = releaseNotesOverflow,
                                        onRetry = { onRetryRepository(repository) },
                                        onDownload = onDownloadAsset,
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp).fillMaxWidth()) {
                        ArrowPreference(
                            title = stringResource(Res.string.import_driver_zip),
                            summary = stringResource(Res.string.import_driver_summary),
                            onClick = { if (!state.isBusy) onOpenZipPicker() },
                        )
                    }
                }
                if (state.isBusy || state.listStatus == DriverListStatus.LOADING) {
                    item { Text(stringResource(Res.string.driver_working), modifier = Modifier.padding(horizontal = 24.dp)) }
                }
                if (state.canRetryList) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
                            Text(
                                if (state.listStatus == DriverListStatus.UNAVAILABLE) stringResource(Res.string.driver_list_error)
                                else stringResource(Res.string.driver_list_stale),
                                color = colorScheme.error,
                            )
                            DriverTextActionButton(
                                text = stringResource(Res.string.retry_driver_list),
                                enabled = !state.isBusy,
                                onClick = onRetryList,
                            )
                        }
                    }
                }
                state.importError?.let { error ->
                    item { Text(importErrorText(error), modifier = Modifier.padding(horizontal = 24.dp), color = colorScheme.error) }
                }
                state.importedDriver?.let { driver ->
                    item {
                        Text(
                            stringResource(Res.string.driver_import_success, driver.name),
                            modifier = Modifier.padding(horizontal = 24.dp),
                            color = colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                state.deleteError?.let { error ->
                    item {
                        Text(
                            deleteErrorText(error, state.deleteResetCount),
                            modifier = Modifier.padding(horizontal = 24.dp),
                            color = colorScheme.error,
                        )
                    }
                }
                item { SmallTitle(text = stringResource(Res.string.installed_drivers)) }
                if (state.showEmptyState) {
                    item { Text(stringResource(Res.string.no_drivers), modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp), color = colorScheme.onSurfaceVariantSummary) }
                }
                items(state.drivers.size) { index ->
                    val driver = state.drivers[index]
                    DriverListItem(
                        driver = driver,
                        isFirst = index == 0,
                        isLast = index == state.drivers.lastIndex,
                    ) {
                        selectedDriverId = it
                    }
                }
                item { Spacer(Modifier.height(bottomPadding)) }
            }

            selectedDriver?.let { driver ->
                val bound = config.driverBindings(driver.driverId, packages).isNotEmpty()
                OverlayDialog(
                    title = driver.name,
                    show = true,
                    onDismissRequest = { selectedDriverId = null },
                ) {
                    OverlayBackHandler { selectedDriverId = null }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        DetailLine(stringResource(Res.string.driver_library), driver.libraryName)
                        DetailLine(stringResource(Res.string.driver_abi), driver.abi)
                        DetailLine(
                            stringResource(Res.string.driver_imported_at),
                            if (driver.importedAtEpochMillis > 0) Instant.fromEpochMilliseconds(driver.importedAtEpochMillis).toString()
                            else stringResource(Res.string.driver_unknown),
                        )
                        DetailLine(stringResource(Res.string.driver_hash), driver.archiveSha256.take(12).ifEmpty { stringResource(Res.string.driver_unknown) })
                        if (bound) {
                            Text(stringResource(Res.string.driver_bound_will_reset), fontSize = 13.sp, color = colorScheme.onSurfaceVariantSummary)
                        }
                        DriverTextActionButton(
                            text = stringResource(Res.string.delete_driver),
                            modifier = Modifier.fillMaxWidth().testTag("driver-delete-entry"),
                            enabled = !state.isBusy,
                            onClick = { selectedDriverId = null; confirmDeleteId = driver.driverId },
                            destructive = true,
                        )
                    }
                }
            }

            pendingDelete?.let { driver ->
                val bindings = config.driverBindings(driver.driverId, packages)
                val resetBindings = bindings.isNotEmpty()
                OverlayDialog(
                    title = stringResource(Res.string.delete_driver),
                    show = true,
                    onDismissRequest = { confirmDeleteId = null },
                ) {
                    OverlayBackHandler { confirmDeleteId = null }
                    Column {
                        Text(
                            when {
                                bindings.size == 1 -> stringResource(
                                    Res.string.confirm_delete_driver_with_reset_one,
                                    driver.name,
                                )
                                resetBindings -> stringResource(
                                    Res.string.confirm_delete_driver_with_reset_many,
                                    driver.name,
                                    bindings.size,
                                )
                                else -> stringResource(Res.string.confirm_delete_driver, driver.name)
                            },
                        )
                        if (resetBindings) {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = 240.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(top = 12.dp, bottom = 4.dp),
                            ) {
                                bindings.forEach { binding ->
                                    DriverBindingItem(binding)
                                }
                            }
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DriverTextActionButton(
                                text = stringResource(if (resetBindings) Res.string.driver_delete_and_reset else Res.string.delete_driver),
                                modifier = Modifier.fillMaxWidth().testTag("driver-delete-confirm"),
                                onClick = { confirmDeleteId = null; onDelete(driver.driverId, resetBindings) },
                                enabled = !state.isBusy,
                                destructive = true,
                            )
                            DriverTextActionButton(
                                text = stringResource(Res.string.cancel),
                                modifier = Modifier.fillMaxWidth().testTag("driver-delete-cancel"),
                                onClick = { confirmDeleteId = null },
                            )
                        }
                    }
                }
            }

            if (showDefaultRepositoriesDialog) {
                OverlayDialog(
                    title = stringResource(Res.string.driver_confirm_add_defaults),
                    show = true,
                    onDismissRequest = { showDefaultRepositoriesDialog = false; onClearSourceError() },
                ) {
                    OverlayBackHandler {
                        showDefaultRepositoriesDialog = false
                        onClearSourceError()
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.driver_confirm_add_defaults_summary))
                        state.sourceActionError?.let { error ->
                            Text(sourceActionErrorText(error), color = colorScheme.error, modifier = Modifier.padding(top = 8.dp), fontSize = 12.sp)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DriverTextActionButton(
                                text = stringResource(Res.string.cancel),
                                modifier = Modifier.weight(1f),
                                onClick = { showDefaultRepositoriesDialog = false },
                                enabled = !sourceActionBusy,
                            )
                            DriverPrimaryButton(
                                text = stringResource(Res.string.add),
                                modifier = Modifier.weight(1f),
                                enabled = !sourceActionBusy,
                                onClick = {
                                    scope.launch {
                                        sourceActionBusy = true
                                        try {
                                            val added = onAddDefaultRepositories()
                                            if (added) showDefaultRepositoriesDialog = false
                                        } finally {
                                            sourceActionBusy = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }

            if (showAddRepositoryDialog) {
                OverlayDialog(
                    title = stringResource(Res.string.driver_add_repository_title),
                    show = true,
                    onDismissRequest = { showAddRepositoryDialog = false; onClearSourceError() },
                ) {
                    OverlayBackHandler {
                        showAddRepositoryDialog = false
                        onClearSourceError()
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        MiuixTextField(
                            value = addRepositoryInput,
                            onValueChange = { addRepositoryInput = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = stringResource(Res.string.driver_repository_url),
                            enabled = !sourceActionBusy,
                        )
                        state.sourceActionError?.let { error ->
                            Text(sourceActionErrorText(error), color = colorScheme.error, modifier = Modifier.padding(top = 6.dp), fontSize = 12.sp)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DriverTextActionButton(
                                text = stringResource(Res.string.cancel),
                                modifier = Modifier.weight(1f),
                                onClick = { showAddRepositoryDialog = false; onClearSourceError() },
                                enabled = !sourceActionBusy,
                            )
                            DriverPrimaryButton(
                                text = stringResource(Res.string.driver_add_repository),
                                modifier = Modifier.weight(1f),
                                enabled = !sourceActionBusy,
                                onClick = {
                                    scope.launch {
                                        sourceActionBusy = true
                                        onClearSourceError()
                                        try {
                                            val added = onAddRepository(addRepositoryInput)
                                            if (added) showAddRepositoryDialog = false
                                        } finally {
                                            sourceActionBusy = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }

            confirmDeleteRepository?.let { repository ->
                OverlayDialog(
                    title = stringResource(Res.string.driver_confirm_delete_repository),
                    show = true,
                    onDismissRequest = { confirmDeleteRepository = null; onClearSourceError() },
                ) {
                    OverlayBackHandler {
                        confirmDeleteRepository = null
                        onClearSourceError()
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.driver_confirm_delete_repository_summary))
                        Spacer(Modifier.height(12.dp))
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DriverTextActionButton(
                                text = stringResource(Res.string.driver_remove_repository),
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !sourceActionBusy,
                                destructive = true,
                                onClick = {
                                    scope.launch {
                                        sourceActionBusy = true
                                        try {
                                            val removed = onRemoveRepository(repository)
                                            if (removed) confirmDeleteRepository = null
                                        } finally {
                                            sourceActionBusy = false
                                        }
                                    }
                                },
                            )
                            DriverTextActionButton(
                                text = stringResource(Res.string.cancel),
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !sourceActionBusy,
                                onClick = { confirmDeleteRepository = null },
                            )
                        }
                    }
                }
            }

            state.download?.let { download ->
                OverlayDialog(
                    title = stringResource(Res.string.driver_download_title),
                    show = true,
                    onDismissRequest = {
                        if (!download.isImporting) {
                            if (download.error == null) onCancelDownload() else onDismissDownload()
                        }
                    },
                ) {
                    OverlayBackHandler {
                        if (!download.isImporting) {
                            if (download.error == null) onCancelDownload() else onDismissDownload()
                        }
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(download.asset.name, fontSize = 13.sp)
                        Spacer(Modifier.height(12.dp))
                        when {
                            download.error != null -> Text(
                                downloadErrorText(download.error),
                                color = colorScheme.error,
                            )
                            download.isImporting -> {
                                InfiniteProgressIndicator()
                                Text(stringResource(Res.string.driver_download_validating), modifier = Modifier.padding(top = 8.dp), color = colorScheme.onSurfaceVariantSummary)
                            }
                            else -> {
                                val fraction = if (download.totalBytes > 0) {
                                    (download.downloadedBytes.toFloat() / download.totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else 0f
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = colorScheme.primary,
                                    trackColor = colorScheme.surfaceContainerHigh,
                                )
                                Text(
                                    stringResource(Res.string.driver_download_progress, formatDriverBytes(download.downloadedBytes), formatDriverBytes(download.totalBytes)),
                                    modifier = Modifier.padding(top = 8.dp),
                                    color = colorScheme.onSurfaceVariantSummary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                            DriverTextActionButton(text = stringResource(
                                if (download.error == null) Res.string.driver_download_cancel else Res.string.driver_download_close,
                            ), enabled = !download.isImporting, onClick = {
                                if (download.error == null) onCancelDownload() else onDismissDownload()
                            })
                        }
                    }
                }
            }

            DriverZipPickerDialog(
                state = state,
                onBrowseDirectory = onBrowseZipDirectory,
                onSelectZip = onSelectZip,
                onRetry = onRetryZipDirectory,
                onCancel = onCancelZipPicker,
                onImport = onImportSelectedZip,
            )
        }
    }
}

@Composable
internal fun DriverPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    MiuixTextButton(
        text = text,
        modifier = modifier,
        onClick = onClick,
        enabled = enabled,
        colors = MiuixButtonDefaults.textButtonColorsPrimary(),
    )
}

@Composable
internal fun DriverTextActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    MiuixTextButton(
        text = text,
        modifier = modifier,
        onClick = onClick,
        enabled = enabled,
        colors = if (destructive) {
            MiuixButtonDefaults.textButtonColors(
                color = colorScheme.errorContainer,
                disabledColor = colorScheme.surfaceContainer,
                textColor = colorScheme.onErrorContainer,
                disabledTextColor = colorScheme.onSurfaceVariantSummary,
            )
        } else {
            MiuixButtonDefaults.textButtonColors()
        },
    )
}

@Composable
private fun RepositorySourceItem(
    repository: String,
    releaseState: DriverRepositoryReleases?,
    isExpanded: Boolean,
    isEnabled: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val repositoryKey = DriverSources.identity(repository) ?: repository.lowercase()
    val subtitle = when {
        releaseState?.isLoading == true -> stringResource(Res.string.driver_release_loading)
        releaseState?.hasError == true -> stringResource(Res.string.driver_repository_retry_hint)
        releaseState?.hasLoaded != true -> stringResource(Res.string.driver_repository_expand_hint)
        releaseState.releases.isEmpty() -> stringResource(Res.string.driver_repository_no_downloads)
        else -> {
            val latestRelease = releaseState.releases.maxByOrNull { it.publishedAt }
            if (latestRelease == null) {
                stringResource(Res.string.driver_repository_no_downloads)
            } else {
                buildList {
                    add(latestRelease.tag)
                    latestRelease.publishedAt.substringBefore('T')
                        .takeIf(String::isNotBlank)
                        ?.let(::add)
                    add(stringResource(Res.string.driver_repository_zip_count, latestRelease.assets.size))
                    if (latestRelease.isPrerelease) {
                        add(stringResource(Res.string.driver_release_prerelease))
                    }
                }.joinToString(" · ")
            }
        }
    }

    BasicComponent(
        modifier = Modifier.fillMaxWidth().testTag("driver-repository-row-$repositoryKey"),
        onClick = onToggle,
        onClickLabel = stringResource(
            if (isExpanded) Res.string.driver_release_collapse else Res.string.driver_release_expand,
        ),
        role = Role.Button,
        enabled = isEnabled,
        endActions = {
            Box(modifier = Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                Icon(
                    if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    modifier = Modifier.size(20.dp),
                    tint = colorScheme.primary,
                    contentDescription = null,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("driver-repository-delete-$repositoryKey"),
                enabled = isEnabled,
                minWidth = 42.dp,
                minHeight = 42.dp,
                cornerRadius = 21.dp,
            ) {
                Icon(
                    MiuixIcons.Symbol.Delete.toImageVector(),
                    modifier = Modifier.size(20.dp),
                    tint = colorScheme.error,
                    contentDescription = stringResource(Res.string.driver_delete_repository_accessibility),
                )
            }
        },
    ) {
        Text(
            repository,
            fontSize = MiuixTheme.textStyles.headline1.fontSize,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onBackground,
            maxLines = if (isExpanded) Int.MAX_VALUE else 1,
            overflow = if (isExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
        )
        Text(
            subtitle,
            fontSize = MiuixTheme.textStyles.body2.fontSize,
            color = colorScheme.onSurfaceVariantSummary,
            maxLines = if (isExpanded) Int.MAX_VALUE else 1,
            overflow = if (isExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
        )
    }
}

private fun Modifier.cardSegmentSeam(color: Color, overlapBottom: Boolean): Modifier {
    if (!overlapBottom || color.alpha != 1f) return this
    return drawBehind {
        if (size.height == 0f) return@drawBehind
        // Extend the opaque edge so fractional scaling cannot expose a seam between segments.
        val bleedTop = (size.height - 2f).coerceAtLeast(0f)
        drawRect(
            color = color,
            topLeft = Offset(0f, bleedTop),
            size = Size(size.width, size.height - bleedTop + 2f),
        )
    }
}

@Composable
private fun Modifier.driverGroupSegment(
    isFirst: Boolean,
    isLast: Boolean,
    outerBottomPadding: Dp = 0.dp,
): Modifier {
    val color = colorScheme.surfaceContainer
    val surface = fillMaxWidth()
        .padding(start = 12.dp, end = 12.dp, bottom = outerBottomPadding)
        .cardSegmentSeam(color, overlapBottom = !isLast)
    val cornerRadius = CardDefaults.CornerRadius
    val topRadius = if (isFirst) cornerRadius else 0.dp
    val bottomRadius = if (isLast) cornerRadius else 0.dp
    if (topRadius == 0.dp && bottomRadius == 0.dp) {
        return surface.background(color)
    }
    return surface.squircleSurface(
        color = color,
        topStart = topRadius,
        topEnd = topRadius,
        bottomEnd = bottomRadius,
        bottomStart = bottomRadius,
    )
}

private data class RepositoryPresentation(
    val visibleState: MutableTransitionState<Boolean>,
    val contentAlpha: Float,
    val heightFraction: Float,
    val releaseKeys: List<String>,
    val liveHeights: List<Int>,
    val animationHeights: List<Int>,
    val useLazyContent: Boolean,
) {
    val contentActive: Boolean
        get() = visibleState.targetState || visibleState.currentState

    val idle: Boolean
        get() = visibleState.isIdle
}

private data class VisibleReleaseItem(
    val index: Int,
    val visibleHeight: Int,
    val fullHeight: Int,
)

private data class VisibleReleaseLayout(
    val items: List<VisibleReleaseItem>,
    val alpha: Float,
)

private fun releaseMeasurementKey(
    repositoryKey: String,
    index: Int,
    release: DriverRelease,
): String = "$repositoryKey|$index|${release.tag}"

private fun releaseHeightsSnapshot(
    releaseKeys: List<String>,
    releaseHeights: SnapshotStateMap<String, Int>,
): List<Int> = releaseKeys.map { releaseHeights[it] ?: 0 }

private fun visibleReleaseItems(
    heights: List<Int>,
    visibleHeight: Int,
): List<VisibleReleaseItem> {
    if (visibleHeight <= 0) return emptyList()
    val items = ArrayList<VisibleReleaseItem>()
    var top = 0
    heights.forEachIndexed { index, height ->
        if (top >= visibleHeight) return items
        if (height > 0) {
            items += VisibleReleaseItem(
                index = index,
                visibleHeight = minOf(height, visibleHeight - top),
                fullHeight = height,
            )
            top += height
        }
    }
    return items
}

private fun Modifier.clipToHeight(visibleHeight: Int): Modifier =
    drawWithContent {
        clipRect(
            left = 0f,
            top = 0f,
            right = size.width,
            bottom = size.height,
        ) {
            this@drawWithContent.drawContent()
        }
    }.layout { measurable, constraints ->
        val placeable = measurable.measure(
            constraints.copy(
                minHeight = 0,
                maxHeight = Constraints.Infinity,
            ),
        )
        val height = visibleHeight.coerceIn(0, placeable.height)
        layout(placeable.width, height) {
            placeable.place(0, 0)
        }
    }

@Composable
private fun rememberRepositoryPresentations(
    repositories: List<String>,
    expandedRepositoryKey: String?,
    repositoryReleases: Map<String, DriverRepositoryReleases>,
    releaseHeights: SnapshotStateMap<String, Int>,
    releaseNotesExpanded: SnapshotStateMap<String, Boolean>,
): Map<String, RepositoryPresentation> {
    val presentations = LinkedHashMap<String, RepositoryPresentation>(repositories.size)
    repositories.forEach { repository ->
        val repositoryKey = DriverSources.identity(repository) ?: repository.lowercase()
        key(repositoryKey) {
            val releaseState = repositoryReleases[repositoryKey]
            val releases = releaseState
                ?.takeIf { it.hasLoaded && !it.isLoading && !it.hasError && it.releases.isNotEmpty() }
                ?.releases
            presentations[repositoryKey] = rememberRepositoryPresentation(
                repositoryKey = repositoryKey,
                isExpanded = expandedRepositoryKey == repositoryKey,
                releases = releases,
                releaseHeights = releaseHeights,
                releaseNotesExpanded = releaseNotesExpanded,
            )
        }
    }
    return presentations
}

@Composable
private fun rememberRepositoryPresentation(
    repositoryKey: String,
    isExpanded: Boolean,
    releases: List<DriverRelease>?,
    releaseHeights: SnapshotStateMap<String, Int>,
    releaseNotesExpanded: SnapshotStateMap<String, Boolean>,
): RepositoryPresentation {
    val releaseKeys = remember(repositoryKey, releases) {
        releases.orEmpty().mapIndexed { index, release ->
            releaseMeasurementKey(repositoryKey, index, release)
        }
    }
    val liveHeights = releaseKeys.map { releaseHeights[it] ?: 0 }
    val allHeightsKnown = releaseKeys.isNotEmpty() && liveHeights.all { it > 0 }
    val visibleState = remember { MutableTransitionState(isExpanded) }
    visibleState.targetState = isExpanded
    var lazyReady by remember(releases) { mutableStateOf(false) }
    val animationHeights = remember(releaseKeys, isExpanded, lazyReady) { liveHeights }
    val animationHeight = animationHeights.sum()
    val transition = rememberTransition(visibleState, label = "repository-content-$repositoryKey")
    val contentAlpha by transition.animateFloat(
        transitionSpec = { spring(stiffness = Spring.StiffnessMediumLow) },
        label = "repository-content-alpha",
    ) { visible -> if (visible) 1f else 0f }
    val heightFraction by transition.animateFloat(
        transitionSpec = {
            spring(
                stiffness = Spring.StiffnessMediumLow,
                visibilityThreshold = 1f / animationHeight.coerceAtLeast(1),
            )
        },
        label = "repository-content-height",
    ) { visible -> if (visible) 1f else 0f }
    val contentActive = visibleState.targetState || visibleState.currentState

    LaunchedEffect(releases, releaseKeys, allHeightsKnown) {
        if (!allHeightsKnown) {
            lazyReady = false
            return@LaunchedEffect
        }
        var previous = releaseHeightsSnapshot(releaseKeys, releaseHeights)
        var stableFrames = 0
        while (true) {
            while (!visibleState.isIdle) withFrameNanos {}
            withFrameNanos {}
            val current = releaseHeightsSnapshot(releaseKeys, releaseHeights)
            if (current == previous) {
                stableFrames++
            } else {
                previous = current
                stableFrames = 0
            }
            if (stableFrames >= 2 && visibleState.isIdle) {
                lazyReady = true
                return@LaunchedEffect
            }
        }
    }

    LaunchedEffect(contentActive, releases) {
        if (!contentActive && releases != null) {
            releases.forEachIndexed { index, release ->
                releaseNotesExpanded.remove(releaseMeasurementKey(repositoryKey, index, release))
            }
        }
    }

    return RepositoryPresentation(
        visibleState = visibleState,
        contentAlpha = contentAlpha,
        heightFraction = heightFraction,
        releaseKeys = releaseKeys,
        liveHeights = liveHeights,
        animationHeights = animationHeights,
        useLazyContent = lazyReady && allHeightsKnown,
    )
}

@Composable
private fun DriverRepositoryReleaseList(
    releaseState: DriverRepositoryReleases?,
    repositoryKey: String,
    enabled: Boolean,
    releaseHeights: SnapshotStateMap<String, Int>,
    releaseNotesExpanded: SnapshotStateMap<String, Boolean>,
    releaseNotesOverflow: SnapshotStateMap<String, Boolean>,
    onRetry: () -> Unit,
    onDownload: (DriverReleaseAsset) -> Unit,
) {
    val currentState = releaseState ?: return
    if (!currentState.isLoading && !currentState.hasError && !currentState.hasLoaded) return

    Column(modifier = Modifier.fillMaxWidth()) {
        when {
            currentState.isLoading -> {
                HorizontalDivider(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    InfiniteProgressIndicator()
                }
            }
            currentState.hasError -> {
                HorizontalDivider(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(stringResource(Res.string.driver_release_load_failed), color = colorScheme.error)
                    DriverTextActionButton(
                        text = stringResource(Res.string.retry_driver_list),
                        onClick = onRetry,
                    )
                }
            }
            currentState.hasLoaded && currentState.releases.isEmpty() -> {
                HorizontalDivider(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Text(
                    stringResource(Res.string.driver_release_empty),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    color = colorScheme.onSurfaceVariantSummary,
                )
            }
            else -> currentState.releases.forEachIndexed { index, release ->
                val releaseKey = releaseMeasurementKey(repositoryKey, index, release)
                DriverReleaseItem(
                    release = release,
                    enabled = enabled,
                    notesExpanded = releaseNotesExpanded[releaseKey] ?: false,
                    notesOverflow = releaseNotesOverflow[releaseKey] ?: false,
                    onNotesExpandedChange = { releaseNotesExpanded[releaseKey] = it },
                    onNotesOverflowChange = { releaseNotesOverflow[releaseKey] = it },
                    onDownload = onDownload,
                    modifier = Modifier.onSizeChanged {
                        if (releaseHeights[releaseKey] != it.height) {
                            releaseHeights[releaseKey] = it.height
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun DriverReleaseItem(
    release: DriverRelease,
    enabled: Boolean,
    notesExpanded: Boolean,
    notesOverflow: Boolean,
    onNotesExpandedChange: (Boolean) -> Unit,
    onNotesOverflowChange: (Boolean) -> Unit,
    onDownload: (DriverReleaseAsset) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        DriverReleaseSection(
            release = release,
            enabled = enabled,
            notesExpanded = notesExpanded,
            notesOverflow = notesOverflow,
            onNotesExpandedChange = onNotesExpandedChange,
            onNotesOverflowChange = onNotesOverflowChange,
            onDownload = onDownload,
        )
    }
}

@Composable
private fun DriverReleaseSection(
    release: DriverRelease,
    enabled: Boolean,
    notesExpanded: Boolean,
    notesOverflow: Boolean,
    onNotesExpandedChange: (Boolean) -> Unit,
    onNotesOverflowChange: (Boolean) -> Unit,
    onDownload: (DriverReleaseAsset) -> Unit,
) {
    val notes = release.notes.trim()
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 16.dp,
                    top = 14.dp,
                    end = 16.dp,
                    bottom = if (notes.isEmpty()) 6.dp else 4.dp,
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(release.title, modifier = Modifier.weight(1f), fontSize = 16.sp, lineHeight = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                release.publishedAt.substringBefore('T'),
                modifier = Modifier.padding(start = 8.dp),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = colorScheme.onSurfaceVariantSummary,
            )
        }
        if (notes.isNotEmpty()) {
            Text(
                text = notes,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = colorScheme.onSurfaceVariantSummary,
                maxLines = if (notesExpanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { layoutResult ->
                    if (!notesExpanded) {
                        val overflow = layoutResult.hasVisualOverflow
                        if (overflow != notesOverflow) onNotesOverflowChange(overflow)
                    }
                },
            )
            if (notesOverflow || notesExpanded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .heightIn(min = 38.dp)
                        .clickable(
                            interactionSource = null,
                            indication = null,
                            enabled = enabled,
                            role = Role.Button,
                        ) { onNotesExpandedChange(!notesExpanded) },
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(if (notesExpanded) Res.string.driver_release_collapse else Res.string.driver_release_expand),
                        color = colorScheme.primary,
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                    )
                }
            }
        }
        release.assets.forEachIndexed { index, asset ->
            if (index > 0) {
                HorizontalDivider(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    asset.name,
                    modifier = Modifier.weight(1f),
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    formatDriverBytes(asset.sizeBytes),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = colorScheme.onSurfaceVariantSummary,
                )
                IconButton(enabled = enabled, onClick = { onDownload(asset) }, minWidth = 42.dp, minHeight = 42.dp, cornerRadius = 21.dp) {
                    Icon(
                        Icons.Default.FileDownload,
                        modifier = Modifier.size(20.dp),
                        tint = colorScheme.primary,
                        contentDescription = stringResource(Res.string.driver_download_install),
                    )
                }
            }
        }
    }
}

@Composable
private fun sourceActionErrorText(error: DriverSourceActionError): String = when (error) {
    DriverSourceActionError.INVALID_REPOSITORY -> stringResource(Res.string.driver_invalid_repository)
    DriverSourceActionError.REPOSITORY_EXISTS -> stringResource(Res.string.driver_repository_exists)
    DriverSourceActionError.SAVE_FAILED -> stringResource(Res.string.driver_repository_save_failed)
}

@Composable
private fun downloadErrorText(error: DriverArchiveError): String = when (error) {
    DriverArchiveError.TRANSFER_FAILED -> stringResource(Res.string.driver_download_failed)
    else -> importErrorText(error)
}

private fun formatDriverBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / (1024 * 1024)} MB"
}

@Composable
private fun DriverBindingItem(binding: DriverAppBinding) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(binding.label, fontSize = 14.sp)
        Text(binding.packageName, fontSize = 12.sp, color = colorScheme.onSurfaceVariantSummary)
        Text(
            modifier = Modifier.testTag("driver-binding-status-${binding.packageName}"),
            text = stringResource(if (binding.isModuleEnabled) Res.string.driver_binding_enabled else Res.string.driver_binding_disabled),
            fontSize = 12.sp,
            color = colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
internal fun DriverListItem(
    driver: DriverInfo,
    modifier: Modifier = Modifier,
    isFirst: Boolean = true,
    isLast: Boolean = true,
    onClick: (String) -> Unit,
) {
    val showDriverDetails = { onClick(driver.driverId) }
    ArrowPreference(
        title = driver.name,
        summary = "${driver.libraryName} · ${driver.abi}",
        modifier = modifier.driverGroupSegment(
            isFirst = isFirst,
            isLast = isLast,
            outerBottomPadding = if (isLast) 12.dp else 0.dp,
        ),
        onClick = showDriverDetails,
    )
}

@Composable
private fun DetailLine(label: String, value: String) {
    Text("$label: $value", modifier = Modifier.padding(bottom = 8.dp), fontSize = 14.sp)
}

@Composable
private fun importErrorText(error: DriverArchiveError): String = when (error) {
    DriverArchiveError.CANCELLED -> stringResource(Res.string.cancel)
    DriverArchiveError.TRANSFER_FAILED, DriverArchiveError.STORAGE_ERROR -> stringResource(Res.string.driver_storage_error)
    DriverArchiveError.UNSUPPORTED_ABI -> stringResource(Res.string.driver_unsupported_abi)
    else -> stringResource(Res.string.driver_invalid_zip)
}

@Composable
private fun deleteErrorText(error: DriverDeleteResult, resetCount: Int): String = if (resetCount > 0) {
    if (resetCount == 1) stringResource(Res.string.driver_delete_error_after_reset_one)
    else stringResource(Res.string.driver_delete_error_after_reset_many, resetCount)
} else when (error) {
    DriverDeleteResult.BOUND -> stringResource(Res.string.driver_bound_cannot_delete)
    DriverDeleteResult.NOT_FOUND -> stringResource(Res.string.driver_not_found)
    DriverDeleteResult.INVALID_ID, DriverDeleteResult.IO_ERROR -> stringResource(Res.string.driver_delete_error)
    DriverDeleteResult.DELETED -> ""
}
