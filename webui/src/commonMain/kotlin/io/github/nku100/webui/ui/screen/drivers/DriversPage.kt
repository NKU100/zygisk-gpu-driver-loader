package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nku100.webui.data.DriverArchiveError
import io.github.nku100.webui.data.DriverDeleteResult
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.data.DriverImportSource
import io.github.nku100.webui.data.DriverImportSourceKind
import io.github.nku100.webui.data.ModuleConfig
import io.github.nku100.webui.data.sanitized
import io.github.nku100.webui.generated.resources.*
import io.github.nku100.webui.platform.isAndroidPlatform
import io.github.nku100.webui.platform.navigationBarBottomPadding
import io.github.nku100.webui.ui.component.AppStatusTag
import io.github.nku100.webui.ui.component.GlassMenuButton
import io.github.nku100.webui.ui.component.OverlayBackHandler
import io.github.nku100.webui.ui.util.rememberDefaultBlurBackdrop
import io.github.nku100.webui.ui.util.rememberGlassTopAppBarBandBrush
import io.github.nku100.webui.ui.util.topBarDefaultWindowInsetsPadding
import io.github.nku100.webui.ui.util.topBarInsetsPadding
import kotlin.time.Instant
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SnackbarDuration
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.SnackbarResult
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassFloatingActionButton
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun DriversPage(
    state: DriversUiState,
    config: ModuleConfig,
    installedPackageNames: Set<String>,
    actions: DriversActions,
    bottomPadding: Dp,
    enableBlur: Boolean,
    isActive: Boolean,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val blurBackdrop = rememberDefaultBlurBackdrop(enableBlur)
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    val pendingDelete = state.drivers.firstOrNull { it.driverId == confirmDeleteId }
    val bindingCounts = remember(config.packageSettings, config.targetPackages, installedPackageNames) {
        config.driverAppCounts(installedPackageNames)
    }
    val sortedDrivers = remember(state.drivers, bindingCounts, state.sortConfig) {
        sortDrivers(state.drivers, bindingCounts, state.sortConfig)
    }
    val listState = rememberLazyListState()
    val firstDriverId = sortedDrivers.firstOrNull()?.driverId
    var previousFirstDriverId by remember { mutableStateOf(firstDriverId) }
    SideEffect {
        // At the top, stay aligned with the app bar instead of following the old first driver's key.
        if (previousFirstDriverId != firstDriverId && !listState.canScrollBackward) {
            listState.requestScrollToItem(0)
        }
        previousFirstDriverId = firstDriverId
    }

    LaunchedEffect(isActive) {
        if (!isActive) {
            confirmDeleteId = null
        }
    }

    Box(Modifier.fillMaxSize()) {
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
                        GlassIconButton(onClick = actions.onOpenRepositories) {
                            Icon(
                                imageVector = MiuixIcons.Symbol.Download.toImageVector(),
                                modifier = Modifier.size(28.dp),
                                tint = colorScheme.onSurface,
                                contentDescription = stringResource(Res.string.driver_repositories_title),
                            )
                        }
                    },
                    actions = {
                        GlassMenuButton(
                            icon = MiuixIcons.Symbol.Sort1.toImageVector(),
                            contentDescription = stringResource(Res.string.menu_sort),
                            backdrop = blurBackdrop,
                        ) { dismiss ->
                            val sortEntries = listOf(
                                DriverSortType.IMPORTED_AT to Res.string.driver_sort_by_imported_at,
                                DriverSortType.NAME to Res.string.driver_sort_by_name,
                                DriverSortType.BOUND_APPS to Res.string.driver_sort_by_bound_apps,
                            )
                            sortEntries.forEach { (type, label) ->
                                GlassPopupItem(
                                    text = stringResource(label),
                                    selected = state.sortConfig.sortType == type,
                                    onClick = {
                                        dismiss()
                                        actions.onUpdateSortConfig(state.sortConfig.withType(type))
                                    },
                                )
                            }
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                                thickness = 1.5.dp,
                            )
                            GlassPopupItem(
                                text = stringResource(Res.string.sort_reverse),
                                selected = state.sortConfig.reversed,
                                onClick = {
                                    dismiss()
                                    actions.onUpdateSortConfig(state.sortConfig.toggleReversed())
                                },
                            )
                        }
                    },
                )
            },
            floatingActionButton = {
                if (isActive) {
                    GlassFloatingActionButton(
                        backdrop = blurBackdrop,
                        modifier = Modifier
                            .padding(end = 8.dp, bottom = bottomPadding + 4.dp)
                            .alpha(if (state.isBusy) 0.55f else 1f),
                        onClick = { if (!state.isBusy) actions.onOpenZipPicker() },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(Res.string.import_driver_zip),
                            modifier = Modifier.size(28.dp),
                            tint = colorScheme.onPrimary,
                        )
                    }
                }
            },
            snackbarHost = {
                if (isActive) {
                    DriverSnackbarHost(
                        notice = state.notice?.takeIf {
                            !state.isBusy && pendingDelete == null && state.importDialog == null
                        },
                        actions = actions,
                    )
                }
            },
            contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Horizontal),
        ) { innerPadding ->
            val layoutDirection = LocalLayoutDirection.current
            val contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 6.dp,
                bottom = bottomPadding + 88.dp,
            )
            PullToRefresh(
                modifier = Modifier
                    .fillMaxSize()
                    .then(blurBackdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier)
                    .padding(
                        start = innerPadding.calculateStartPadding(layoutDirection),
                        end = innerPadding.calculateEndPadding(layoutDirection),
                    ),
                isRefreshing = state.isRefreshing,
                pullToRefreshState = rememberPullToRefreshState(),
                onRefresh = actions.onRefresh,
                refreshTexts = listOf(
                    stringResource(Res.string.pull_to_refresh),
                    stringResource(Res.string.release_to_refresh),
                    stringResource(Res.string.refreshing),
                    stringResource(Res.string.done),
                ),
                contentPadding = contentPadding,
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .scrollEndHaptic()
                        .overScrollVertical()
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                    state = listState,
                    contentPadding = contentPadding,
                    verticalArrangement = if (sortedDrivers.isEmpty()) Arrangement.Center else Arrangement.Top,
                    overscrollEffect = null,
                ) {
                    if (sortedDrivers.isEmpty()) {
                        item { DriverListPlaceholder(state, actions.onRefresh) }
                    }
                    items(items = sortedDrivers, key = { it.driverId }) { driver ->
                        DriverListItem(
                            driver = driver,
                            appCounts = bindingCounts[driver.driverId] ?: DriverAppCounts(),
                            onClickBind = { actions.onOpenDriverApps(driver.driverId) },
                            onClickUninstall = { confirmDeleteId = driver.driverId },
                        )
                    }
                }
            }
        }

        if (isActive) {
            DriverDeleteDialog(
                driver = pendingDelete,
                backdrop = blurBackdrop,
                busy = state.isBusy,
                onDismiss = { confirmDeleteId = null },
                onConfirm = { driverId ->
                    confirmDeleteId = null
                    actions.onDelete(driverId, state.isBound(driverId, config))
                },
            )
        }
        DriverImportDialog(
            state = state.importDialog?.takeIf { it.asset == null },
            actions = actions,
            backdrop = blurBackdrop,
        )
    }
}

@Composable
private fun DriverListPlaceholder(state: DriversUiState, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            state.listStatus == DriverListStatus.LOADING -> InfiniteProgressIndicator()
            state.canRetryList -> {
                Text(
                    text = stringResource(Res.string.driver_list_error),
                    modifier = Modifier.padding(horizontal = 24.dp),
                    color = colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                )
                DriverTextActionButton(
                    text = stringResource(Res.string.retry_driver_list),
                    enabled = !state.isBusy,
                    onClick = onRetry,
                )
            }
            state.showEmptyState -> CatalogEmptyState(
                stringResource(Res.string.no_drivers),
                stringResource(Res.string.import_driver_summary),
            )
        }
    }
}

@Composable
private fun DriverSnackbarHost(notice: DriverNotice?, actions: DriversActions) {
    val host = remember { SnackbarHostState() }
    val message = when (notice) {
        null -> null
        is DriverNotice.RefreshFailed -> stringResource(Res.string.driver_list_stale)
        is DriverNotice.DeleteFailed -> when {
            notice.resetCount == 1 -> stringResource(Res.string.driver_delete_error_after_reset_one)
            notice.resetCount > 1 -> stringResource(Res.string.driver_delete_error_after_reset_many, notice.resetCount)
            notice.result == DriverDeleteResult.BOUND -> stringResource(Res.string.driver_bound_cannot_delete)
            notice.result == DriverDeleteResult.NOT_FOUND -> stringResource(Res.string.driver_not_found)
            else -> stringResource(Res.string.driver_delete_error)
        }
    }
    val retry = if (notice is DriverNotice.RefreshFailed) stringResource(Res.string.driver_apps_retry) else null
    LaunchedEffect(notice) {
        host.newestSnackbarData()?.dismiss()
        if (notice == null || message == null) return@LaunchedEffect
        try {
            val result = host.showSnackbar(
                message = message,
                actionLabel = retry,
                duration = if (retry != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) actions.onRefresh()
        } finally {
            actions.onDismissNotice(notice)
        }
    }
    SnackbarHost(state = host)
}

@Composable
private fun DriverDeleteDialog(
    driver: DriverInfo?,
    backdrop: LayerBackdrop?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var lastDriverName by remember { mutableStateOf<String?>(null) }
    if (driver != null) lastDriverName = driver.name
    if (lastDriverName == null) return

    // The overlay host can miss a busy-state change while composing its first frame.
    val currentBusy by rememberUpdatedState(busy)
    val currentConfirm by rememberUpdatedState {
        if (!busy && driver != null) onConfirm(driver.driverId)
    }

    OverlayBackHandler(enabled = driver != null, onBack = onDismiss)
    GlassDialog(
        show = driver != null,
        backdrop = backdrop,
        modifier = if (isAndroidPlatform) Modifier else Modifier.padding(bottom = navigationBarBottomPadding()),
        title = stringResource(Res.string.driver_uninstall_title),
        onDismissRequest = onDismiss,
    ) {
        Column {
            Text(
                text = stringResource(Res.string.confirm_delete_driver, lastDriverName.orEmpty()),
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                GlassDialogButton(
                    modifier = Modifier.weight(1f).testTag("driver-delete-cancel"),
                    onClick = onDismiss,
                ) {
                    Text(stringResource(Res.string.cancel))
                }
                GlassDialogButton(
                    modifier = Modifier.weight(1f).testTag("driver-delete-confirm"),
                    role = GlassDialogButtonRole.Primary,
                    enabled = !currentBusy,
                    onClick = { currentConfirm() },
                ) {
                    Text(stringResource(Res.string.driver_uninstall))
                }
            }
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
internal fun DriverListItem(
    driver: DriverInfo,
    appCounts: DriverAppCounts,
    modifier: Modifier = Modifier,
    onClickBind: () -> Unit,
    onClickUninstall: () -> Unit,
) {
    val sourceLabel = driverSourceLabel(driver.source)
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp)
            .testTag("driver-card-${driver.driverId}"),
        insideMargin = PaddingValues(16.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = driver.name,
                modifier = Modifier.weight(1f).widthIn(min = 112.dp).alignByBaseline(),
                fontSize = 17.sp,
                fontWeight = FontWeight(550),
                color = colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (appCounts.enabled > 0) {
                AppStatusTag(
                    isEnabled = true,
                    count = appCounts.enabled,
                    modifier = Modifier.padding(start = 8.dp).alignByBaseline(),
                )
            }
            if (appCounts.configured > 0) {
                AppStatusTag(
                    isEnabled = false,
                    count = appCounts.configured,
                    modifier = Modifier.padding(start = 8.dp).alignByBaseline(),
                )
            }
        }
        Text(
            text = driver.libraryName,
            modifier = Modifier.padding(top = 2.dp),
            fontSize = 12.sp,
            fontWeight = FontWeight(550),
            color = colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = stringResource(Res.string.driver_imported_at) +
                ": " + driverImportedAtLabel(driver.importedAtEpochMillis, detailed = false),
            modifier = Modifier.padding(bottom = 1.dp),
            fontSize = 12.sp,
            fontWeight = FontWeight(550),
            color = colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (sourceLabel != null) {
            Text(
                text = sourceLabel,
                modifier = Modifier.padding(bottom = 1.dp),
                fontSize = 12.sp,
                fontWeight = FontWeight(550),
                color = colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 8.dp),
            thickness = 0.5.dp,
            color = colorScheme.outline.copy(alpha = 0.5f),
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DriverCardActionButton(
                text = stringResource(Res.string.driver_apps_title),
                icon = MiuixIcons.Symbol.Link.toImageVector(weight = SymbolWeights.Max),
                modifier = Modifier.testTag("driver-bind-apps-${driver.driverId}"),
                onClick = onClickBind,
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                DriverCardActionButton(
                    text = stringResource(Res.string.driver_uninstall),
                    icon = MiuixIcons.Symbol.Delete.toImageVector(),
                    modifier = Modifier.testTag("driver-uninstall-${driver.driverId}"),
                    onClick = onClickUninstall,
                )
            }
        }
    }
}

@Composable
private fun DriverCardActionButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actionTint = colorScheme.onSurface.copy(alpha = 0.9f)
    IconButton(
        onClick = onClick,
        modifier = modifier,
        minHeight = 35.dp,
        minWidth = 35.dp,
        backgroundColor = colorScheme.secondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                modifier = Modifier.size(20.dp),
                tint = actionTint,
                contentDescription = null,
            )
            Text(
                text = text,
                modifier = Modifier.padding(start = 4.dp, end = 3.dp),
                color = actionTint,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun driverSourceLabel(source: DriverImportSource): String? {
    val normalized = source.sanitized()
    return when (normalized.kind) {
        DriverImportSourceKind.ONLINE_RELEASE -> if (normalized.releaseTag.isNotEmpty()) {
            stringResource(Res.string.driver_source_online_release, normalized.repository, normalized.releaseTag)
        } else {
            normalized.repository
        }
        DriverImportSourceKind.LOCAL_ZIP -> stringResource(
            Res.string.driver_source_local_zip,
            normalized.fileName,
        )
        DriverImportSourceKind.UNKNOWN -> null
    }
}

@Composable
private fun driverImportedAtLabel(epochMillis: Long, detailed: Boolean): String =
    if (epochMillis > 0) {
        Instant.fromEpochMilliseconds(epochMillis).toString().let { timestamp ->
            if (detailed) timestamp else timestamp.substringBefore('T')
        }
    } else {
        stringResource(Res.string.driver_unknown)
    }

@Composable
internal fun importErrorText(error: DriverArchiveError): String = when (error) {
    DriverArchiveError.CANCELLED -> stringResource(Res.string.cancel)
    DriverArchiveError.INVALID_ZIP -> stringResource(Res.string.driver_invalid_zip)
    DriverArchiveError.TRANSFER_FAILED -> stringResource(Res.string.driver_transfer_failed)
    DriverArchiveError.STORAGE_ERROR -> stringResource(Res.string.driver_storage_error)
    DriverArchiveError.INVALID_ARCHIVE_HASH -> stringResource(Res.string.driver_invalid_archive_hash)
    DriverArchiveError.INVALID_ENTRY_PATH -> stringResource(Res.string.driver_invalid_entry_path)
    DriverArchiveError.SYMBOLIC_LINK -> stringResource(Res.string.driver_symbolic_link)
    DriverArchiveError.MISSING_META_JSON -> stringResource(Res.string.driver_missing_meta_json)
    DriverArchiveError.INVALID_META_JSON_ENTRY -> stringResource(Res.string.driver_invalid_meta_json)
    DriverArchiveError.MISSING_LIBRARY_NAME -> stringResource(Res.string.driver_missing_library_name)
    DriverArchiveError.DUPLICATE_LIBRARY_NAME -> stringResource(Res.string.driver_duplicate_library_name)
    DriverArchiveError.LIBRARY_OUTSIDE_ROOT -> stringResource(Res.string.driver_library_outside_root)
    DriverArchiveError.LIBRARY_NOT_FOUND -> stringResource(Res.string.driver_library_not_found)
    DriverArchiveError.LIBRARY_NAME_MISMATCH -> stringResource(Res.string.driver_library_name_mismatch)
    DriverArchiveError.UNSUPPORTED_ABI -> stringResource(Res.string.driver_unsupported_abi)
}
