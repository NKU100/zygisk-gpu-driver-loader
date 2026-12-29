package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOutCubic
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import io.github.nku100.webui.app.CatalogProblem
import io.github.nku100.webui.app.ReleaseState
import io.github.nku100.webui.data.DriverSources
import io.github.nku100.webui.generated.resources.Res
import io.github.nku100.webui.generated.resources.add
import io.github.nku100.webui.generated.resources.back
import io.github.nku100.webui.generated.resources.cancel
import io.github.nku100.webui.generated.resources.driver_add_repository
import io.github.nku100.webui.generated.resources.driver_add_repository_title
import io.github.nku100.webui.generated.resources.driver_invalid_repository
import io.github.nku100.webui.generated.resources.driver_repositories_title
import io.github.nku100.webui.generated.resources.driver_repository_exists
import io.github.nku100.webui.generated.resources.driver_repository_save_failed
import io.github.nku100.webui.generated.resources.more_options
import io.github.nku100.webui.generated.resources.repo_list_add_defaults
import io.github.nku100.webui.generated.resources.repo_list_author
import io.github.nku100.webui.generated.resources.repo_list_collapse
import io.github.nku100.webui.generated.resources.repo_list_empty
import io.github.nku100.webui.generated.resources.repo_list_empty_summary
import io.github.nku100.webui.generated.resources.repo_list_expand
import io.github.nku100.webui.generated.resources.repo_list_failed
import io.github.nku100.webui.generated.resources.repo_list_imported
import io.github.nku100.webui.generated.resources.repo_list_input_hint
import io.github.nku100.webui.generated.resources.repo_list_loading
import io.github.nku100.webui.generated.resources.repo_list_no_downloads
import io.github.nku100.webui.generated.resources.repo_list_no_releases
import io.github.nku100.webui.generated.resources.repo_list_open_history
import io.github.nku100.webui.generated.resources.repo_list_remove
import io.github.nku100.webui.generated.resources.repo_list_remove_confirm
import io.github.nku100.webui.generated.resources.repo_list_remove_notice
import io.github.nku100.webui.generated.resources.repo_list_stars
import io.github.nku100.webui.platform.isAndroidPlatform
import io.github.nku100.webui.platform.navigationBarBottomPadding
import io.github.nku100.webui.platform.releaseDate
import io.github.nku100.webui.ui.component.EditableInputField
import io.github.nku100.webui.ui.component.GlassMenuButton
import io.github.nku100.webui.ui.component.OverlayBackHandler
import io.github.nku100.webui.ui.component.StatusTag
import io.github.nku100.webui.ui.component.hideEditableInput
import io.github.nku100.webui.ui.component.readEditableInputValue
import io.github.nku100.webui.ui.util.rememberDefaultBlurBackdrop
import io.github.nku100.webui.ui.util.rememberGlassTopAppBarBandBrush
import io.github.nku100.webui.ui.util.topBarDefaultWindowInsetsPadding
import io.github.nku100.webui.ui.util.topBarInsetsPadding
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.MoreCircle
import top.yukonga.miuix.kmp.icon.symbol.Unstar
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private enum class Edit { ADD, DEFAULTS, REMOVE }

@Composable
internal fun RepositoryListScreen(
    state: DriversUiState,
    actions: DriversActions,
    rows: Map<String, ReleaseState>,
    problem: CatalogProblem?,
    onDismissProblem: () -> Unit,
    onVisible: (List<String>) -> Unit,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
    bottomPadding: Dp,
    enableBlur: Boolean,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberDefaultBlurBackdrop(enableBlur)
    val listState = rememberLazyListState()
    val missing = remember(state.repositories) { missingDefaultRepositories(state.repositories) }
    val imported = remember(state.drivers, state.listStatus) { state.repositoryImportCounts() }
    var edit by remember { mutableStateOf<Edit?>(null) }
    val visibleCallback by rememberUpdatedState(onVisible)
    LaunchedEffect(listState, state.repositories) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
            .distinctUntilChanged()
            .collect { indices -> visibleCallback(visibleRepositoryNames(state.repositories, indices)) }
    }

    Scaffold(
        topBar = {
            GlassTopAppBar(
                title = stringResource(Res.string.driver_repositories_title),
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
                            stringResource(Res.string.back),
                            Modifier.size(28.dp),
                            tint = colorScheme.onBackground,
                        )
                    }
                },
                actions = {
                    GlassMenuButton(
                        icon = MiuixIcons.Symbol.MoreCircle.toImageVector(),
                        contentDescription = stringResource(Res.string.more_options),
                        backdrop = backdrop,
                    ) { dismiss ->
                        fun open(action: Edit) {
                            dismiss()
                            actions.onClearSourceError()
                            edit = action
                        }
                        GlassPopupItem(text = stringResource(Res.string.driver_add_repository), onClick = { open(Edit.ADD) })
                        if (missing.isNotEmpty()) {
                            GlassPopupItem(text = stringResource(Res.string.repo_list_add_defaults), onClick = { open(Edit.DEFAULTS) })
                        }
                        if (state.repositories.isNotEmpty()) {
                            HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), thickness = 1.dp)
                            GlassPopupItem(text = stringResource(Res.string.repo_list_remove), onClick = { open(Edit.REMOVE) })
                        }
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal),
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .then(backdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier),
            contentPadding = padding,
            overscrollEffect = null,
        ) {
            if (state.repositories.isEmpty()) {
                item {
                    CatalogEmptyState(
                        stringResource(Res.string.repo_list_empty),
                        stringResource(Res.string.repo_list_empty_summary),
                    )
                }
            }
            itemsIndexed(state.repositories, key = { _, name -> name.lowercase() }) { index, repository ->
                if (index == 0) Spacer(Modifier.height(6.dp))
                val key = repository.lowercase()
                RepositoryCard(repository, rows[key] ?: ReleaseState(), imported[key] ?: 0) { onOpen(repository) }
            }
            item { Spacer(Modifier.height(bottomPadding)) }
        }

        RepositoryEditor(edit, state, actions, backdrop) { edit = null }
        CatalogProblemDialog(problem.takeIf { edit == null }, backdrop, onDismissProblem)
    }
}

@Composable
private fun RepositoryCard(repository: String, row: ReleaseState, imported: Int, onOpen: () -> Unit) {
    val secondary = colorScheme.onSurfaceVariantSummary
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),
        onClick = onOpen,
        insideMargin = PaddingValues(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                repository.substringAfter('/'), modifier = Modifier.weight(1f, fill = false),
                fontSize = 17.sp, fontWeight = FontWeight(550), color = colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (imported > 0) {
                StatusTag(
                    label = stringResource(Res.string.repo_list_imported, imported),
                    backgroundColor = colorScheme.secondaryContainer.copy(alpha = 0.8f),
                    contentColor = colorScheme.onSecondaryContainer,
                    singleLine = true,
                    fontSize = 12.sp,
                )
            }
        }
        Text(
            stringResource(Res.string.repo_list_author, repository.substringBefore('/')),
            modifier = Modifier.padding(top = 2.dp, bottom = 1.dp),
            fontSize = 12.sp, fontWeight = FontWeight(550), color = secondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (row.description.isNotBlank()) RepositoryDescription(row.description)
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 8.dp),
            thickness = 0.5.dp,
            color = colorScheme.outline.copy(alpha = 0.5f),
        )
        RepositoryFooter(row)
    }
}

@Composable
private fun RepositoryDescription(description: String) {
    var expanded by rememberSaveable(description) { mutableStateOf(false) }
    var overflows by remember(description) { mutableStateOf(false) }
    val progress = animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = if (expanded) tween(280) else tween(320, easing = EaseInOutCubic),
        label = "Repository description",
    )
    val showFull by remember { derivedStateOf { progress.value > 0f } }
    val toggle = if (overflows) {
        Modifier.clickable(
            interactionSource = null,
            indication = null,
            onClickLabel = stringResource(if (expanded) Res.string.repo_list_collapse else Res.string.repo_list_expand),
        ) { expanded = !expanded }.clipToBounds()
    } else Modifier
    // Keep drawing the full text while shrinking. Switch to the ellipsis only at the last frame.
    Layout(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp).then(toggle),
        content = {
            Text(
                description, fontSize = 14.sp, color = colorScheme.onSurfaceVariantSummary,
                maxLines = 4, overflow = TextOverflow.Ellipsis,
                onTextLayout = { overflows = it.hasVisualOverflow },
            )
            if (showFull) Text(description, fontSize = 14.sp, color = colorScheme.onSurfaceVariantSummary)
        },
    ) { texts, constraints ->
        val summary = texts.first().measure(constraints)
        val visible = texts.getOrNull(1)?.measure(constraints) ?: summary
        layout(summary.width, lerp(summary.height, visible.height, progress.value)) {
            visible.placeRelative(0, 0)
        }
    }
}

@Composable
private fun RepositoryFooter(row: ReleaseState) {
    val secondary = colorScheme.onSurfaceVariantSummary
    val latest = row.latest
    val alpha = remember(latest?.id) { Animatable(if (latest == null) 1f else 0f) }
    LaunchedEffect(latest?.id) { if (latest != null) alpha.animateTo(1f, tween(160)) }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 16.dp).graphicsLayer { this.alpha = alpha.value },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            val status = repositoryRowStatus(row)
            if (status == RepositoryRowStatus.LOADING) {
                InfiniteProgressIndicator(Modifier.size(14.dp))
                Spacer(Modifier.size(8.dp))
            }
            val version = when (status) {
                RepositoryRowStatus.LATEST -> latest?.title.orEmpty()
                RepositoryRowStatus.LOADING -> stringResource(Res.string.repo_list_loading)
                RepositoryRowStatus.FAILED -> stringResource(Res.string.repo_list_failed)
                RepositoryRowStatus.HISTORY -> stringResource(Res.string.repo_list_open_history)
                RepositoryRowStatus.NO_DOWNLOADS -> stringResource(Res.string.repo_list_no_downloads)
                RepositoryRowStatus.NO_RELEASES -> stringResource(Res.string.repo_list_no_releases)
            }
            Text(
                version, modifier = Modifier.weight(1f, fill = false),
                color = if (status == RepositoryRowStatus.HISTORY) colorScheme.primary else secondary,
                fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            repositoryStarLabel(row.stars)?.let { label ->
                Icon(
                    MiuixIcons.Symbol.Unstar.toImageVector(),
                    contentDescription = stringResource(Res.string.repo_list_stars),
                    modifier = Modifier.padding(start = 12.dp).size(14.dp).offset(y = (-0.5).dp),
                    tint = secondary,
                )
                Text(label, Modifier.padding(start = 4.dp), color = secondary, fontSize = 12.sp, maxLines = 1)
            }
        }
        if (latest != null) {
            val language = LocalLocale.current.language
            val date = remember(latest.publishedAt, language) {
                releaseDate(latest.publishedAt.substringBefore('T'), language)
            }
            if (date.isNotEmpty()) Text(date, color = secondary, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun RepositoryEditor(
    edit: Edit?,
    state: DriversUiState,
    actions: DriversActions,
    backdrop: LayerBackdrop?,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(edit)
    val error by rememberUpdatedState(state.sourceActionError)
    var retained by remember { mutableStateOf<Edit?>(null) }
    if (edit != null) SideEffect { retained = edit }
    val mode = edit ?: retained ?: return
    val repositories = remember(mode) { state.repositories }
    val options = remember(mode) {
        if (mode == Edit.DEFAULTS) missingDefaultRepositories(repositories) else repositories
    }
    var selected by remember(mode) {
        mutableStateOf(if (mode == Edit.DEFAULTS) options.toSet() else emptySet())
    }
    var input by remember(mode) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun close() {
        if (!busy) {
            hideEditableInput()
            actions.onClearSourceError()
            onClose()
        }
    }

    fun submit() {
        if (busy || latest == null) return
        val value = if (mode == Edit.ADD) readEditableInputValue(input) else ""
        val chosen = options.filter { it in selected }
        busy = true
        scope.launch {
            val saved = try {
                when (mode) {
                    Edit.ADD -> actions.onAddRepository(value)
                    Edit.DEFAULTS -> actions.onAddDefaultRepositories(chosen)
                    Edit.REMOVE -> actions.onRemoveRepositories(chosen)
                }
            } finally {
                busy = false
            }
            if (saved) close()
        }
    }

    val title = when (mode) {
        Edit.ADD -> Res.string.driver_add_repository_title
        Edit.DEFAULTS -> Res.string.repo_list_add_defaults
        Edit.REMOVE -> Res.string.repo_list_remove
    }
    OverlayBackHandler(enabled = edit != null, onBack = ::close)
    GlassDialog(
        show = edit != null,
        backdrop = backdrop,
        title = stringResource(title),
        modifier = if (isAndroidPlatform) Modifier else Modifier.padding(bottom = navigationBarBottomPadding()),
        onDismissRequest = ::close,
        onDismissFinished = { if (latest == null) retained = null },
    ) {
        Column {
            val normalized = DriverSources.normalize(input)
            val duplicate = normalized != null && repositories.any { it.equals(normalized, ignoreCase = true) }
            val invalid = mode == Edit.ADD && input.isNotBlank() && normalized == null
            if (mode == Edit.ADD) {
                EditableInputField(
                    value = input,
                    onValueChange = {
                        input = it
                        actions.onClearSourceError()
                    },
                    singleLine = true,
                    enabled = latest != null && !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(Res.string.repo_list_input_hint),
                    Modifier.padding(top = 6.dp), fontSize = 12.sp, color = colorScheme.onSurfaceVariantSummary,
                )
            } else {
                if (mode == Edit.REMOVE) {
                    Text(
                        stringResource(Res.string.repo_list_remove_notice),
                        Modifier.padding(bottom = 8.dp), fontSize = 13.sp, color = colorScheme.onSurfaceVariantSummary,
                    )
                }
                Column(
                    Modifier.weight(1f, fill = false).heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                ) {
                    for (name in options) {
                        val checked = name in selected
                        Row(
                            Modifier.fillMaxWidth().toggleable(checked, enabled = !busy, role = Role.Checkbox) {
                                selected = if (it) selected + name else selected - name
                                actions.onClearSourceError()
                            }.heightIn(min = 56.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(name.substringAfter('/'), fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(name.substringBefore('/'), fontSize = 12.sp, color = colorScheme.onSurfaceVariantSummary)
                            }
                            Checkbox(
                                state = if (checked) ToggleableState.On else ToggleableState.Off,
                                enabled = !busy,
                                onClick = null,
                            )
                        }
                    }
                }
            }
            val message = when {
                invalid || error == DriverSourceActionError.INVALID_REPOSITORY -> Res.string.driver_invalid_repository
                duplicate || error == DriverSourceActionError.REPOSITORY_EXISTS -> Res.string.driver_repository_exists
                error == DriverSourceActionError.SAVE_FAILED -> Res.string.driver_repository_save_failed
                else -> null
            }
            if (message != null) {
                Text(stringResource(message), Modifier.padding(top = 6.dp), color = colorScheme.error, fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                GlassDialogButton(modifier = Modifier.weight(1f), enabled = !busy, onClick = ::close) {
                    Text(stringResource(Res.string.cancel))
                }
                GlassDialogButton(
                    modifier = Modifier.weight(1f),
                    role = GlassDialogButtonRole.Primary,
                    enabled = !busy && if (mode == Edit.ADD) normalized != null && !duplicate else selected.isNotEmpty(),
                    onClick = ::submit,
                ) {
                    Text(stringResource(if (mode == Edit.REMOVE) Res.string.repo_list_remove_confirm else Res.string.add))
                }
            }
        }
    }
}
