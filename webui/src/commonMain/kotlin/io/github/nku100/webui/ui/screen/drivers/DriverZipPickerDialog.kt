package io.github.nku100.webui.ui.screen.drivers

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.nku100.webui.data.DriverPathEntry
import io.github.nku100.webui.data.DriverPathError
import io.github.nku100.webui.ui.component.OverlayBackHandler
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BreadcrumbBar
import top.yukonga.miuix.kmp.basic.BreadcrumbBarDefaults
import top.yukonga.miuix.kmp.basic.BreadcrumbItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import io.github.nku100.webui.generated.resources.Res
import io.github.nku100.webui.generated.resources.cancel
import io.github.nku100.webui.generated.resources.driver_picker_access_denied
import io.github.nku100.webui.generated.resources.driver_picker_empty
import io.github.nku100.webui.generated.resources.driver_picker_folder_accessibility
import io.github.nku100.webui.generated.resources.driver_picker_import
import io.github.nku100.webui.generated.resources.driver_picker_invalid_path
import io.github.nku100.webui.generated.resources.driver_picker_retry
import io.github.nku100.webui.generated.resources.driver_picker_selected_accessibility
import io.github.nku100.webui.generated.resources.driver_picker_storage_error
import io.github.nku100.webui.generated.resources.driver_picker_storage_root
import io.github.nku100.webui.generated.resources.driver_picker_title
import io.github.nku100.webui.generated.resources.driver_picker_zip_accessibility
import io.github.nku100.webui.generated.resources.driver_working

@Composable
internal fun DriverZipPickerDialog(
    state: DriversUiState,
    onBrowseDirectory: (String) -> Unit,
    onSelectZip: (DriverPathEntry) -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onImport: () -> Unit,
) {
    if (!state.zipPicker.isOpen) return

    // The overlay host composes separately and can miss a directory result during its first frame.
    val currentState by rememberUpdatedState(state)
    OverlayDialog(
        title = stringResource(Res.string.driver_picker_title),
        show = true,
        onDismissRequest = onCancel,
    ) {
        val picker = currentState.zipPicker
        val isBusy = currentState.isBusy
        val canBrowse = !picker.isLoading && !isBusy
        val browseDirectory: (String) -> Unit = { path ->
            if (canBrowse && path != picker.path) onBrowseDirectory(path)
        }

        OverlayBackHandler(backDepth = picker.breadcrumbPaths().size) {
            if (canBrowse) {
                picker.parentPath()?.let(browseDirectory) ?: onCancel()
            }
        }

        Column(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp, max = 600.dp),
            ) {
                BreadcrumbHeader(
                    picker = picker,
                    onBrowseDirectory = browseDirectory,
                    enabled = canBrowse,
                )
                Crossfade(
                    targetState = picker.copy(selectedFileName = null),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) { directory ->
                    DirectoryContent(
                        directory = directory,
                        picker = picker,
                        isBusy = isBusy,
                        onBrowseDirectory = browseDirectory,
                        onSelectZip = onSelectZip,
                        onRetry = onRetry,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DriverTextActionButton(
                        text = stringResource(Res.string.cancel),
                        modifier = Modifier.weight(1f),
                        onClick = onCancel,
                        enabled = !isBusy,
                    )
                    DriverPrimaryButton(
                        text = stringResource(
                            if (isBusy) Res.string.driver_working else Res.string.driver_picker_import,
                        ),
                        modifier = Modifier.weight(1f),
                        onClick = onImport,
                        enabled = canBrowse && picker.selectedZipPath != null && picker.error == null,
                    )
                }
            }
        }
    }
}

@Composable
private fun BreadcrumbHeader(
    picker: DriverZipPickerState,
    onBrowseDirectory: (String) -> Unit,
    enabled: Boolean,
) {
    val paths = picker.breadcrumbPaths()
    val rootLabel = stringResource(Res.string.driver_picker_storage_root)
    val items = paths.mapIndexed { index, path ->
        BreadcrumbItem(
            path = path,
            text = if (index == 0) rootLabel else path.substringAfterLast('/'),
        )
    }
    BreadcrumbBar(
        items = items,
        onItemClick = { index -> onBrowseDirectory(paths[index]) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        enabled = enabled,
        colors = BreadcrumbBarDefaults.breadcrumbBarColors(
            separatorColor = colorScheme.onSurfaceVariantActions.copy(alpha = 0.55f),
        ),
    )
}

@Composable
private fun DirectoryContent(
    directory: DriverZipPickerState,
    picker: DriverZipPickerState,
    isBusy: Boolean,
    onBrowseDirectory: (String) -> Unit,
    onSelectZip: (DriverPathEntry) -> Unit,
    onRetry: () -> Unit,
) {
    val directoryEnabled = !isBusy && !picker.isLoading && directory.path == picker.path
    Box(Modifier.fillMaxSize()) {
        when {
            directory.isLoading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                InfiniteProgressIndicator()
            }
            directory.error != null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = when (directory.error) {
                        DriverPathError.INVALID_PATH -> stringResource(Res.string.driver_picker_invalid_path)
                        DriverPathError.ACCESS_DENIED -> stringResource(Res.string.driver_picker_access_denied)
                        DriverPathError.STORAGE_ERROR -> stringResource(Res.string.driver_picker_storage_error)
                    },
                    color = colorScheme.error,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                MiuixTextButton(
                    text = stringResource(Res.string.driver_picker_retry),
                    onClick = onRetry,
                    enabled = !picker.isLoading && directory.path == picker.path,
                )
            }
            else -> Column(Modifier.fillMaxSize()) {
                if (directory.entries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(Res.string.driver_picker_empty),
                            color = colorScheme.onSurfaceVariantSummary,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .scrollEndHaptic()
                            .overScrollVertical(),
                        overscrollEffect = null,
                    ) {
                        items(
                            items = directory.entries,
                            key = { entry -> entry.name },
                        ) { entry ->
                            val selected = directory.path == picker.path &&
                                picker.selectedFileName == entry.name
                            val description = when {
                                entry.isDirectory -> stringResource(
                                    Res.string.driver_picker_folder_accessibility,
                                    entry.name,
                                )
                                selected -> stringResource(
                                    Res.string.driver_picker_selected_accessibility,
                                    entry.name,
                                )
                                else -> stringResource(
                                    Res.string.driver_picker_zip_accessibility,
                                    entry.name,
                                )
                            }
                            DriverPathRow(
                                title = entry.name,
                                leadingIcon = if (entry.isDirectory) {
                                    MiuixIcons.Symbol.Folder.toImageVector()
                                } else {
                                    MiuixIcons.Symbol.File.toImageVector()
                                },
                                contentDescription = description,
                                enabled = directoryEnabled,
                                isSelected = selected,
                                showNavigationArrow = entry.isDirectory,
                                showSelectionIndicator = !entry.isDirectory,
                                onClick = {
                                    if (entry.isDirectory) {
                                        directory.childPath(entry)?.let(onBrowseDirectory)
                                    } else {
                                        onSelectZip(entry)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DriverPathRow(
    title: String,
    leadingIcon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSelected: Boolean = false,
    showNavigationArrow: Boolean = false,
    showSelectionIndicator: Boolean = false,
) {
    BasicComponent(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                this.contentDescription = contentDescription
                if (showSelectionIndicator) {
                    selected = isSelected
                }
            },
        startAction = {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = if (enabled) colorScheme.onSurfaceVariantSummary else colorScheme.disabledOnSecondaryVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        endActions = when {
            showNavigationArrow -> {
                {
                    Icon(
                        imageVector = MiuixIcons.Symbol.Next.toImageVector(weight = SymbolWeights.Light),
                        contentDescription = null,
                        tint = if (enabled) {
                            colorScheme.onSurfaceVariantActions
                        } else {
                            colorScheme.disabledOnSecondaryVariant
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            showSelectionIndicator -> {
                {
                    Box(Modifier.clearAndSetSemantics {}) {
                        RadioButton(
                            selected = isSelected,
                            onClick = null,
                            enabled = enabled,
                        )
                    }
                }
            }
            else -> null
        },
        onClick = onClick,
        role = if (showSelectionIndicator) Role.RadioButton else Role.Button,
        enabled = enabled,
    ) {
        Text(
            text = title,
            color = if (enabled) colorScheme.onBackground else colorScheme.disabledOnSecondaryVariant,
            fontSize = MiuixTheme.textStyles.headline1.fontSize,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
