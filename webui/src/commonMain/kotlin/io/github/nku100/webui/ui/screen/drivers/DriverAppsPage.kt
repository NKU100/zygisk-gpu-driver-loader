package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nku100.webui.app.AppSortConfig
import io.github.nku100.webui.app.AppSortType
import io.github.nku100.webui.data.DriverInfo
import io.github.nku100.webui.generated.resources.Res
import io.github.nku100.webui.generated.resources.back
import io.github.nku100.webui.generated.resources.configured
import io.github.nku100.webui.generated.resources.driver_apps_bound_other_driver
import io.github.nku100.webui.generated.resources.driver_apps_discard_all
import io.github.nku100.webui.generated.resources.driver_apps_no_matches
import io.github.nku100.webui.generated.resources.driver_apps_save_count
import io.github.nku100.webui.generated.resources.driver_apps_selected_driver
import io.github.nku100.webui.generated.resources.driver_apps_show_modified
import io.github.nku100.webui.generated.resources.driver_apps_title
import io.github.nku100.webui.generated.resources.driver_apps_unconfigured
import io.github.nku100.webui.generated.resources.menu_sort
import io.github.nku100.webui.generated.resources.more_options
import io.github.nku100.webui.generated.resources.search
import io.github.nku100.webui.generated.resources.search_apps
import io.github.nku100.webui.generated.resources.show_system_apps
import io.github.nku100.webui.generated.resources.sort_by_name
import io.github.nku100.webui.generated.resources.sort_by_package_name
import io.github.nku100.webui.generated.resources.sort_reverse
import io.github.nku100.webui.generated.resources.system_driver
import io.github.nku100.webui.generated.resources.targeted
import io.github.nku100.webui.platform.PackageInfo
import io.github.nku100.webui.ui.component.AppIconImage
import io.github.nku100.webui.ui.component.GlassMenuButton
import io.github.nku100.webui.ui.component.SearchPanelOverlay
import io.github.nku100.webui.ui.component.SearchPanelPhase
import io.github.nku100.webui.ui.component.SearchPanelState
import io.github.nku100.webui.ui.component.SearchResultStatus
import io.github.nku100.webui.ui.component.SearchTopBarAnim
import io.github.nku100.webui.ui.component.SearchTriggerButton
import io.github.nku100.webui.ui.component.StatusTag
import io.github.nku100.webui.ui.component.rememberSearchBarTopPadding
import io.github.nku100.webui.ui.util.rememberDefaultBlurBackdrop
import io.github.nku100.webui.ui.util.rememberGlassTopAppBarBandBrush
import io.github.nku100.webui.ui.util.topBarDefaultWindowInsetsPadding
import io.github.nku100.webui.ui.util.topBarInsetsPadding
import kotlin.math.abs
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassFloatingActionButton
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.MoreCircle
import top.yukonga.miuix.kmp.icon.symbol.NextForward
import top.yukonga.miuix.kmp.icon.symbol.Save
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun DriverAppsPage(
    driver: DriverInfo,
    packages: List<PackageInfo>,
    installedDrivers: List<DriverInfo>,
    draft: DriverAppsDraft,
    query: String,
    sortConfig: AppSortConfig,
    showSystemApps: Boolean,
    onlyModified: Boolean,
    saving: Boolean,
    searchPanel: SearchPanelState,
    bottomPadding: Dp,
    enableBlur: Boolean,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSortConfigChange: (AppSortConfig) -> Unit,
    onToggleShowSystemApps: () -> Unit,
    onToggleOnlyModified: () -> Unit,
    onDiscardAll: () -> Unit,
    onTogglePackage: (String) -> Unit,
    onSave: () -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val blurBackdrop = rememberDefaultBlurBackdrop(enableBlur)
    val showTopBar = searchPanel.phase == SearchPanelPhase.Collapsed ||
        searchPanel.phase == SearchPanelPhase.Collapsing
    val dynamicTopPadding = rememberSearchBarTopPadding(scrollBehavior)
    val imeBottomPadding = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val searchBottomSpace = maxOf(bottomPadding, imeBottomPadding)
    val sortedPackages = remember(packages, draft.driverId, draft.baselines, sortConfig) {
        sortDriverApps(packages, draft, sortConfig)
    }
    val displayPackages = remember(sortedPackages, draft, showSystemApps, onlyModified) {
        filterDriverApps(
            packages = sortedPackages,
            draft = draft,
            showSystemApps = showSystemApps,
            onlyModified = onlyModified,
        )
    }
    val searchResults = remember(displayPackages, query) {
        searchDriverApps(displayPackages, query)
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                SearchTopBarAnim(visible = showTopBar) {
                    GlassTopAppBar(
                        title = stringResource(Res.string.driver_apps_title),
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
                        actions = {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SearchTriggerButton(
                                    label = stringResource(Res.string.search),
                                    phase = searchPanel.phase,
                                    onClick = searchPanel::expand,
                                )
                                GlassMenuButton(
                                    icon = MiuixIcons.Symbol.Sort1.toImageVector(),
                                    contentDescription = stringResource(Res.string.menu_sort),
                                    backdrop = blurBackdrop,
                                ) { dismiss ->
                                    val sortEntries = listOf(
                                        AppSortType.NAME to Res.string.sort_by_name,
                                        AppSortType.PACKAGE_NAME to Res.string.sort_by_package_name,
                                    )
                                    sortEntries.forEach { (type, label) ->
                                        GlassPopupItem(
                                            text = stringResource(label),
                                            selected = sortConfig.sortType == type,
                                            onClick = {
                                                dismiss()
                                                onSortConfigChange(sortConfig.withType(type))
                                            },
                                        )
                                    }
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                                        thickness = 1.5.dp,
                                    )
                                    GlassPopupItem(
                                        text = stringResource(Res.string.sort_reverse),
                                        selected = sortConfig.reversed,
                                        onClick = {
                                            dismiss()
                                            onSortConfigChange(sortConfig.toggleReversed())
                                        },
                                    )
                                }
                                GlassMenuButton(
                                    icon = MiuixIcons.Symbol.MoreCircle.toImageVector(),
                                    contentDescription = stringResource(Res.string.more_options),
                                    backdrop = blurBackdrop,
                                ) { dismiss ->
                                    GlassPopupItem(
                                        text = stringResource(Res.string.show_system_apps),
                                        selected = showSystemApps,
                                        onClick = {
                                            dismiss()
                                            onToggleShowSystemApps()
                                        },
                                    )
                                    GlassPopupItem(
                                        text = stringResource(Res.string.driver_apps_show_modified),
                                        selected = onlyModified,
                                        enabled = draft.hasChanges,
                                        onClick = {
                                            dismiss()
                                            onToggleOnlyModified()
                                        },
                                    )
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                                        thickness = 1.5.dp,
                                    )
                                    GlassPopupItem(
                                        text = stringResource(Res.string.driver_apps_discard_all),
                                        enabled = draft.hasChanges && !saving,
                                        onClick = {
                                            dismiss()
                                            onDiscardAll()
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            },
            contentWindowInsets = WindowInsets.systemBars
                .add(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Horizontal),
        ) { innerPadding ->
            DriverAppsList(
                packages = displayPackages,
                driver = driver,
                installedDrivers = installedDrivers,
                draft = draft,
                contentPadding = innerPadding,
                bottomSpace = bottomPadding + 88.dp,
                scrollBehavior = scrollBehavior,
                blurBackdrop = blurBackdrop,
                onTogglePackage = if (saving) null else onTogglePackage,
            )
        }

        SearchPanelOverlay(
            state = searchPanel,
            label = stringResource(Res.string.search_apps),
            query = query,
            onQueryChange = onQueryChange,
            resultStatus = if (query.isBlank()) SearchResultStatus.Default else SearchResultStatus.Results,
            isActive = true,
            onCancel = { searchPanel.collapse() },
            defaultContent = {
                DriverAppsOverlayList(
                    packages = displayPackages,
                    driver = driver,
                    installedDrivers = installedDrivers,
                    draft = draft,
                    bottomSpace = searchBottomSpace,
                    onTogglePackage = if (saving) null else onTogglePackage,
                )
            },
            resultContent = {
                if (searchResults.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(top = 24.dp, start = 24.dp, end = 24.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Text(
                            text = stringResource(Res.string.driver_apps_no_matches),
                            color = colorScheme.onSurfaceVariantSummary,
                            fontSize = 14.sp,
                        )
                    }
                } else {
                    DriverAppsOverlayList(
                        packages = searchResults,
                        driver = driver,
                        installedDrivers = installedDrivers,
                        draft = draft,
                        bottomSpace = searchBottomSpace,
                        onTogglePackage = if (saving) null else onTogglePackage,
                    )
                }
            },
            onCloseCompleted = { onQueryChange("") },
            topPadding = dynamicTopPadding,
        )

        val searchCollapsed = searchPanel.phase == SearchPanelPhase.Collapsed
        val showSave = searchCollapsed && draft.hasChanges
        AnimatedVisibility(
            visible = showSave,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 20.dp, bottom = bottomPadding + 16.dp),
            enter = fadeIn(GlassMotion.fadeIn()) +
                scaleIn(GlassMotion.scaleIn(), initialScale = 0.72f),
            exit = if (searchCollapsed) {
                fadeOut(GlassMotion.fadeOut()) + scaleOut(GlassMotion.scaleOut(), targetScale = 0.72f)
            } else {
                ExitTransition.None
            },
        ) {
            GlassFloatingActionButton(
                backdrop = blurBackdrop,
                modifier = Modifier.alpha(if (saving) 0.55f else 1f),
                onClick = { if (showSave && !saving) onSave() },
            ) {
                if (saving) {
                    InfiniteProgressIndicator(modifier = Modifier.size(28.dp))
                } else {
                    Icon(
                        imageVector = MiuixIcons.Symbol.Save.toImageVector(),
                        contentDescription = if (showSave) {
                            val count = draft.modifiedCount
                            pluralStringResource(Res.plurals.driver_apps_save_count, count, count)
                        } else {
                            null
                        },
                        modifier = Modifier.size(28.dp),
                        tint = colorScheme.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun DriverAppsList(
    packages: List<PackageInfo>,
    driver: DriverInfo,
    installedDrivers: List<DriverInfo>,
    draft: DriverAppsDraft,
    contentPadding: PaddingValues,
    bottomSpace: Dp,
    scrollBehavior: ScrollBehavior,
    blurBackdrop: LayerBackdrop?,
    onTogglePackage: ((String) -> Unit)?,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxHeight()
            .scrollEndHaptic()
            .overScrollVertical()
            .nestedScroll(scrollBehavior.nestedScrollConnection)
            .then(blurBackdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier),
        contentPadding = contentPadding,
        overscrollEffect = null,
    ) {
        item { DriverAppsHeader(driver) }
        if (packages.isEmpty()) {
            item {
                Text(
                    text = stringResource(Res.string.driver_apps_no_matches),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
                    color = colorScheme.onSurfaceVariantSummary,
                    fontSize = 14.sp,
                )
            }
        } else {
            items(packages, key = { it.packageName }) { pkg ->
                DriverAppItem(
                    packageInfo = pkg,
                    selection = draft.selectionFor(pkg.packageName),
                    status = driverAppStatus(pkg.packageName, driver, draft, installedDrivers),
                    onClick = onTogglePackage?.let { toggle -> { toggle(pkg.packageName) } },
                )
            }
        }
        item { Spacer(Modifier.height(bottomSpace)) }
    }
}

@Composable
private fun DriverAppsOverlayList(
    packages: List<PackageInfo>,
    driver: DriverInfo,
    installedDrivers: List<DriverInfo>,
    draft: DriverAppsDraft,
    bottomSpace: Dp,
    onTogglePackage: ((String) -> Unit)?,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical(),
    ) {
        item { Spacer(Modifier.height(6.dp)) }
        if (packages.isEmpty()) {
            item {
                Text(
                    text = stringResource(Res.string.driver_apps_no_matches),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
                    color = colorScheme.onSurfaceVariantSummary,
                    fontSize = 14.sp,
                )
            }
        } else {
            items(packages, key = { it.packageName }) { pkg ->
                DriverAppItem(
                    packageInfo = pkg,
                    selection = draft.selectionFor(pkg.packageName),
                    status = driverAppStatus(pkg.packageName, driver, draft, installedDrivers),
                    onClick = onTogglePackage?.let { toggle -> { toggle(pkg.packageName) } },
                )
            }
        }
        item { Spacer(Modifier.height(bottomSpace)) }
    }
}

@Composable
private fun DriverAppsHeader(driver: DriverInfo) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(top = 6.dp, bottom = 14.dp),
    ) {
        Text(
            text = driver.name,
            color = colorScheme.onSurface,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = driver.libraryName,
            modifier = Modifier.padding(top = 2.dp),
            color = colorScheme.onSurfaceVariantSummary,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DriverAppItem(
    packageInfo: PackageInfo,
    selection: DriverAppSelection,
    status: DriverAppStatusDisplay,
    onClick: (() -> Unit)?,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp)
            .testTag("driver-app-row-${packageInfo.packageName}"),
        onClick = onClick,
        showIndication = onClick != null,
        insideMargin = PaddingValues(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIconImage(
                iconModel = packageInfo.iconModel,
                packageName = packageInfo.packageName,
                contentDescription = packageInfo.label,
                size = 46.dp,
            )
            DriverAppContent(
                packageInfo = packageInfo,
                status = status,
                selection = selection,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
            )
            Checkbox(
                state = selection.toToggleableState(),
                enabled = onClick != null,
                onClick = onClick,
                modifier = Modifier.testTag("driver-app-checkbox-${packageInfo.packageName}"),
            )
        }
    }
}

private data class DriverAppStatusDisplay(
    val baseline: DriverAppSelection,
    val from: String?,
    val enabledLabel: String,
)

@Composable
private fun DriverAppContent(
    packageInfo: PackageInfo,
    status: DriverAppStatusDisplay,
    selection: DriverAppSelection,
    modifier: Modifier = Modifier,
) {
    val unconfigured = stringResource(Res.string.driver_apps_unconfigured)
    val nameSize = 16.sp
    val packageSize = 12.sp
    val changed = selection != status.baseline
    val reveal = animateFloatAsState(
        targetValue = if (changed) 1f else 0f,
        animationSpec = GlassMotion.default(),
        label = "Driver tag visibility",
    )
    Layout(
        modifier = modifier,
        content = {
            Column {
                Text(
                    text = packageInfo.label,
                    color = colorScheme.onSurface,
                    fontSize = nameSize,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = packageInfo.packageName,
                    modifier = Modifier.padding(top = 1.dp),
                    color = colorScheme.onSurfaceVariantSummary,
                    fontSize = packageSize,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DriverAppStatusTag(status.from ?: unconfigured, status.baseline == DriverAppSelection.ON)
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = MiuixIcons.Symbol.NextForward.toImageVector(),
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(11.dp),
                )
                when (status.baseline) {
                    DriverAppSelection.ON -> DriverAppStatusTag(unconfigured, false)
                    DriverAppSelection.OFF -> DriverAppStatusTag(status.enabledLabel, true)
                    DriverAppSelection.INDETERMINATE ->
                        DriverAppPendingTag(selection, unconfigured, status.enabledLabel)
                }
            }
        },
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (appText, savedTag, pendingTag) = children
        val text = appText.measure(loose)
        val gap = 4.dp.roundToPx()
        val available = (constraints.maxWidth - gap).coerceAtLeast(0)
        // Split a crowded line evenly, giving unused room to the longer driver name.
        val firstWidth = savedTag.maxIntrinsicWidth(Constraints.Infinity)
        val toLimit = maxOf(available / 2, available - firstWidth)
        val to = pendingTag.measure(loose.copy(maxWidth = toLimit))
        val from = savedTag.measure(loose.copy(maxWidth = available - to.width))
        val tagsHeight = maxOf(from.height, to.height)
        // Font scaling is nonlinear on Android. Scale each line at its own font size.
        val nameHeight = (nameSize.toPx() * 1.5f).roundToInt()
        val packageHeight = (packageSize.toPx() * 1.2f).roundToInt()
        val textSlot = maxOf(text.height, nameHeight + 1.dp.roundToPx() + packageHeight)
        val tagSlot = maxOf(tagsHeight, (11.sp.toPx() * 1.5f).roundToInt() + 4.dp.roundToPx())
        val height = textSlot + gap + tagSlot
        // Measure once for the expanded state. Only placement changes during the transition.
        layout(constraints.maxWidth, height) {
            val progress = reveal.value.coerceIn(0f, 1f)
            val expanded = (textSlot - text.height) / 2
            val collapsed = if (status.from == null) (height - text.height) / 2 else expanded
            text.placeRelative(0, (collapsed + (expanded - collapsed) * progress).roundToInt())
            val fromY = textSlot + gap + (tagSlot - from.height) / 2
            if (status.from != null) {
                from.placeRelative(0, fromY)
            } else if (progress > 0f) {
                from.placeRelativeWithLayer(0, fromY) {
                    alpha = progress
                    translationY = (1f - progress) * gap
                }
            }
            if (progress > 0f) {
                val toY = textSlot + gap + (tagSlot - to.height) / 2
                to.placeRelativeWithLayer(from.width + gap, toY) {
                    alpha = progress
                    translationY = (1f - progress) * gap
                }
            }
        }
    }
}

@Composable
private fun DriverAppPendingTag(
    selection: DriverAppSelection,
    unconfigured: String,
    enabled: String,
) {
    // Fade through zero, so the two possible labels never overlap or change the width.
    val phase = animateFloatAsState(
        targetValue = when (selection) {
            DriverAppSelection.OFF -> -1f
            DriverAppSelection.INDETERMINATE -> 0f
            DriverAppSelection.ON -> 1f
        },
        animationSpec = tween(220),
        label = "Driver tag replacement",
    )
    Layout(content = {
        DriverAppStatusTag(unconfigured, false)
        DriverAppStatusTag(enabled, true)
    }) { children, constraints ->
        val off = children[0].measure(constraints)
        val on = children[1].measure(constraints)
        val height = maxOf(off.height, on.height)
        layout(maxOf(off.width, on.width), height) {
            val value = phase.value
            if (value != 0f) {
                val tag = if (value > 0f) on else off
                tag.placeRelativeWithLayer(0, (height - tag.height) / 2) {
                    alpha = abs(value)
                }
            }
        }
    }
}

@Composable
private fun DriverAppStatusTag(label: String, isEnabled: Boolean) {
    StatusTag(
        label = label,
        singleLine = true,
        backgroundColor = if (isEnabled) colorScheme.primary.copy(alpha = 0.12f)
            else colorScheme.secondaryContainer.copy(alpha = 0.8f),
        contentColor = if (isEnabled) colorScheme.primary else colorScheme.onSurfaceVariantSummary,
    )
}

@Composable
private fun driverAppStatus(
    packageName: String,
    currentDriver: DriverInfo,
    draft: DriverAppsDraft,
    installedDrivers: List<DriverInfo>,
): DriverAppStatusDisplay {
    val saved = draft.baseline(packageName) ?: DriverAppBaseline(packageName)
    val before = saved.selection(draft.driverId)
    val systemDriver = saved.driverId.isEmpty() && saved.hookEnabled
    val from = when {
        before == DriverAppSelection.ON -> stringResource(Res.string.targeted)
        before == DriverAppSelection.INDETERMINATE -> stringResource(Res.string.configured)
        systemDriver -> stringResource(Res.string.driver_apps_selected_driver, stringResource(Res.string.system_driver))
        saved.driverId.isNotEmpty() -> {
            val name = installedDrivers.firstOrNull { it.driverId == saved.driverId }?.name
            if (name.isNullOrBlank()) {
                stringResource(Res.string.driver_apps_bound_other_driver)
            } else {
                stringResource(Res.string.driver_apps_selected_driver, name)
            }
        }
        else -> null
    }
    val enabledLabel = if (before == DriverAppSelection.OFF && from != null && currentDriver.name.isNotBlank()) {
        currentDriver.name
    } else {
        stringResource(Res.string.targeted)
    }
    return DriverAppStatusDisplay(before, from, enabledLabel)
}

private fun DriverAppSelection.toToggleableState(): ToggleableState = when (this) {
    DriverAppSelection.ON -> ToggleableState.On
    DriverAppSelection.INDETERMINATE -> ToggleableState.Indeterminate
    DriverAppSelection.OFF -> ToggleableState.Off
}
