package io.github.nku100.webui.ui

import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.nku100.webui.app.AppViewModel
import io.github.nku100.webui.app.BackAction
import io.github.nku100.webui.app.BackSnapshot
import io.github.nku100.webui.app.ReleaseState
import io.github.nku100.webui.app.canHandleBack
import io.github.nku100.webui.app.pendingBackDepth
import io.github.nku100.webui.app.resolveBack
import io.github.nku100.webui.data.DriverRelease
import io.github.nku100.webui.platform.DeviceInfo
import io.github.nku100.webui.platform.HostVisibilityEffect
import io.github.nku100.webui.platform.readDeviceInfo
import io.github.nku100.webui.platform.PlatformBackDispatcher
import io.github.nku100.webui.platform.PlatformKind
import io.github.nku100.webui.platform.navigationBarBottomPadding
import io.github.nku100.webui.platform.platformKind
import io.github.nku100.webui.platform.rememberDriverZipPicker
import io.github.nku100.webui.ui.component.GlassMenuHost
import io.github.nku100.webui.ui.component.LocalOverlayBackState
import io.github.nku100.webui.ui.component.OverlayBackState
import io.github.nku100.webui.ui.component.SearchPanelState
import io.github.nku100.webui.ui.document.DocumentPage
import io.github.nku100.webui.ui.navigation.LocalNavigator
import io.github.nku100.webui.ui.navigation.Route
import io.github.nku100.webui.ui.navigation.rememberNavigator
import io.github.nku100.webui.ui.screen.BottomTab
import io.github.nku100.webui.ui.screen.apps.AppProfileActions
import io.github.nku100.webui.ui.screen.apps.AppProfilePage
import io.github.nku100.webui.ui.screen.apps.AppProfileUiState
import io.github.nku100.webui.ui.screen.drivers.DriverAppsRoute
import io.github.nku100.webui.ui.screen.drivers.DriverReleasesPage
import io.github.nku100.webui.ui.screen.drivers.DriversActions
import io.github.nku100.webui.ui.screen.drivers.ReleaseNotesPage
import io.github.nku100.webui.ui.screen.drivers.RepositoryListScreen
import io.github.nku100.webui.ui.screen.logs.LogsActions
import io.github.nku100.webui.ui.screen.logs.LogsRoute
import io.github.nku100.webui.ui.screen.settings.AboutPage
import io.github.nku100.webui.ui.screen.settings.ThemeSettingsActions
import io.github.nku100.webui.ui.screen.settings.ThemeSettingsPage
import io.github.nku100.webui.ui.screen.settings.ThemeSettingsUiState
import io.github.nku100.webui.ui.shell.AppShell
import io.github.nku100.webui.ui.shell.ShellBackState
import io.github.nku100.webui.ui.theme.AppTheme
import io.github.nku100.webui.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException

@Composable
fun App() {
    val viewModel = viewModel { AppViewModel() }
    App(viewModel)
}

@Composable
fun App(viewModel: AppViewModel) {
    val container = viewModel.container
    val moduleState by container.moduleController.state.collectAsState()
    val appsState by container.appsController.state.collectAsState()
    val logsState by container.logsController.state.collectAsState()
    val driversState by container.driversController.state.collectAsState()

    var hostVisible by remember { mutableStateOf(true) }
    HostVisibilityEffect { visible ->
        if (visible && !hostVisible) container.moduleController.refreshRoot()
        hostVisible = visible
    }
    val deviceInfo by produceState(DeviceInfo(), viewModel) {
        withFrameNanos { }
        value = try {
            readDeviceInfo()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DeviceInfo()
        }
        value = value.copy(gpu = viewModel.systemGpuInfo.await())
    }

    val navigator = rememberNavigator(Route.Main)
    val catalog = container.driversController.catalog
    val currentRoute = navigator.current()
    var openedNotes by retain { mutableStateOf<DriverRelease?>(null) }
    LaunchedEffect(currentRoute) {
        when (currentRoute) {
            Route.DriverRepositories -> catalog.visible(emptyList())
            is Route.DriverReleases -> catalog.enter(currentRoute.repository, resume = openedNotes != null)
            else -> catalog.leave()
        }
        if (currentRoute !is Route.DriverReleaseNotes) openedNotes = null
    }
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { BottomTab.entries.size })
    val mainPagerState = io.github.nku100.webui.ui.screen.rememberMainPagerState(pagerState, scope)
    val shellBackState = remember { ShellBackState(mainPagerState.selectedPage) }
    val appsSearchPanel = remember { SearchPanelState() }
    val overlayBackState = remember { OverlayBackState() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val openZipPicker = rememberDriverZipPicker { container.driversController.importDriverZip(it) }
    val driversActions = remember(container.driversController, navigator, openZipPicker) {
        DriversActions(
            onOpenRepositories = { navigator.push(Route.DriverRepositories) },
            onOpenDriverApps = { navigator.push(Route.DriverApps(it)) },
            onOpenZipPicker = openZipPicker,
            onDelete = { driverId, resetBindings ->
                container.driversController.deleteDriver(driverId, resetBindings)
            },
            onRefresh = { container.driversController.refreshDrivers() },
            onDismissNotice = container.driversController::dismissNotice,
            onUpdateSortConfig = container.driversController::updateSortConfig,
            onAddRepository = container.driversController::addDriverRepository,
            onAddDefaultRepositories = container.driversController::addDefaultDriverRepositories,
            onRemoveRepositories = container.driversController::removeDriverRepositories,
            onClearSourceError = container.driversController::clearDriverSourceActionError,
            onDownloadAsset = container.driversController::downloadDriverAsset,
            onCancelDownload = container.driversController::cancelDriverDownload,
            onDismissImport = container.driversController::dismissDriverImport,
        )
    }
    val logsActions = remember(container.logsController) {
        LogsActions(
            onRefresh = container.logsController::refresh,
            onClear = container.logsController::clear,
            onSelectPage = container.logsController::selectPage,
            onQueryChanged = container.logsController::onQueryChanged,
            onSelectLevel = container.logsController::selectLevel,
            onClearSearch = container.logsController::clearSearch,
        )
    }

    LaunchedEffect(pagerState.currentPage) {
        mainPagerState.syncPage()
    }

    fun performBack() {
        val snapshot = BackSnapshot(
            routeDepth = navigator.backStackSize(),
            selectedTab = shellBackState.selectedTab,
            searchOpen = shellBackState.searchOpen,
            overlayDepth = overlayBackState.depth,
        )
        when (resolveBack(snapshot)) {
            BackAction.HideIme -> keyboardController?.hide()
            BackAction.PopRoute -> navigator.pop()
            BackAction.CollapseSearch -> shellBackState.collapseActiveSearch()
            BackAction.GoHome -> shellBackState.goHome()
            BackAction.Exit -> Unit
        }
    }

    val backSnapshot = BackSnapshot(
        routeDepth = navigator.backStackSize(),
        selectedTab = shellBackState.selectedTab,
        searchOpen = shellBackState.searchOpen,
        overlayDepth = overlayBackState.depth,
    )
    val dispatcherEnabled = when (platformKind) {
        PlatformKind.ANDROID ->
            backSnapshot.routeDepth == 1 &&
                (backSnapshot.searchOpen || backSnapshot.selectedTab != BottomTab.HOME.ordinal)
        PlatformKind.KERNELSU_WEBVIEW -> canHandleBack(backSnapshot)
    }
    val backDepth = pendingBackDepth(backSnapshot)
    PlatformBackDispatcher(
        enabled = dispatcherEnabled,
        backDepth = backDepth,
        onBack = { performBack() },
    )

    val config = moduleState.config
    AppTheme(
        themeMode = moduleState.themeMode,
        enableMonet = config.enableMonet,
        pageScale = config.pageScale,
    ) {
        CompositionLocalProvider(
            LocalNavigator provides navigator,
            LocalOverlayBackState provides overlayBackState,
        ) {
            NavDisplay(
                backStack = navigator.backStack,
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                ),
                onBack = { performBack() },
                transitionSpec = {
                    slideInHorizontally(initialOffsetX = { it }) togetherWith
                        slideOutHorizontally(targetOffsetX = { -it })
                },
                popTransitionSpec = {
                    slideInHorizontally(initialOffsetX = { -it }) togetherWith
                        slideOutHorizontally(targetOffsetX = { it })
                },
                predictivePopTransitionSpec = { _ ->
                    slideInHorizontally(initialOffsetX = { -it }) togetherWith
                        slideOutHorizontally(targetOffsetX = { it })
                },
                entryProvider = entryProvider {
                    entry<Route.Main> {
                        GlassMenuHost {
                            AppShell(
                                moduleState = moduleState,
                                deviceInfo = deviceInfo,
                                appsState = appsState,
                                driversState = driversState,
                                moduleController = container.moduleController,
                                appsController = container.appsController,
                                driversActions = driversActions,
                                pagerState = pagerState,
                                mainPagerState = mainPagerState,
                                appsSearchPanel = appsSearchPanel,
                                shellBackState = shellBackState,
                            )
                        }
                    }
                    entry<Route.Logs> {
                        GlassMenuHost {
                            LogsRoute(
                                state = logsState,
                                actions = logsActions,
                                onBack = { navigator.pop() },
                                enableBlur = config.enableBlur,
                            )
                        }
                    }
                    entry<Route.About> {
                        AboutPage(
                            bottomPadding = navigationBarBottomPadding(),
                            onBack = { navigator.pop() },
                            metadata = moduleState.moduleMetadata,
                            visible = hostVisible && navigator.current() == Route.About,
                            onOpenNotices = { navigator.push(Route.Document("THIRD_PARTY_NOTICES.md")) },
                            enableBlur = config.enableBlur,
                        )
                    }
                    entry<Route.Document> { key ->
                        DocumentPage(
                            path = key.path,
                            bottomPadding = navigationBarBottomPadding(),
                            onOpenDocument = { path ->
                                if (navigator.current() == key && path != key.path) {
                                    navigator.push(Route.Document(path))
                                }
                            },
                            onBack = { navigator.pop() },
                            enableBlur = config.enableBlur,
                        )
                    }
                    entry<Route.DriverRepositories> {
                        val rows by catalog.states.collectAsState()
                        val problem by catalog.notice.collectAsState()
                        GlassMenuHost {
                            RepositoryListScreen(
                                state = driversState,
                                actions = driversActions,
                                rows = rows,
                                problem = problem.takeIf { currentRoute == Route.DriverRepositories },
                                onDismissProblem = catalog::dismiss,
                                onVisible = { names ->
                                    if (navigator.current() == Route.DriverRepositories) catalog.visible(names)
                                },
                                onOpen = { repository ->
                                    if (navigator.current() == Route.DriverRepositories) {
                                        navigator.push(Route.DriverReleases(repository))
                                    }
                                },
                                onBack = { navigator.pop() },
                                bottomPadding = navigationBarBottomPadding(),
                                enableBlur = config.enableBlur,
                            )
                        }
                    }
                    entry<Route.DriverReleases> { key ->
                        val rows by catalog.states.collectAsState()
                        val problem by catalog.notice.collectAsState()
                        DriverReleasesPage(
                            repository = key.repository,
                            view = rows[key.repository.lowercase()] ?: ReleaseState(),
                            drivers = driversState,
                            actions = driversActions,
                            problem = problem.takeIf { currentRoute == key },
                            onDismissProblem = catalog::dismiss,
                            onBack = { navigator.pop() },
                            onRefresh = { catalog.refresh(key.repository) },
                            onMore = { manual -> catalog.more(key.repository, manual) },
                            onNotes = { release ->
                                if (navigator.current() == key) {
                                    openedNotes = release
                                    navigator.push(Route.DriverReleaseNotes(key.repository, release.id))
                                }
                            },
                            bottomPadding = navigationBarBottomPadding(),
                            enableBlur = config.enableBlur,
                        )
                    }
                    entry<Route.DriverReleaseNotes> { key ->
                        val release = remember(key) {
                            openedNotes?.takeIf { it.id == key.releaseId && it.repository.equals(key.repository, true) }
                        }
                        if (release != null) {
                            ReleaseNotesPage(
                                release = release,
                                onBack = { navigator.pop() },
                                bottomPadding = navigationBarBottomPadding(),
                                enableBlur = config.enableBlur,
                            )
                        } else {
                            LaunchedEffect(key) { if (navigator.current() == key) navigator.pop() }
                        }
                    }
                    entry<Route.DriverApps> { key ->
                        val installed = driversState.drivers.firstOrNull { it.driverId == key.driverId }
                        // Keep a dirty editor open when another client removes this driver.
                        val initial = retain(key.driverId) { installed }
                        val driver = installed ?: initial
                        if (driver == null) {
                            LaunchedEffect(key.driverId) {
                                navigator.pop()
                            }
                        } else {
                            GlassMenuHost {
                                DriverAppsRoute(
                                    driver = driver,
                                    appsState = appsState,
                                    moduleState = moduleState,
                                    installedDrivers = driversState.drivers,
                                    onBack = { navigator.pop() },
                                    onRetry = {
                                        if (!moduleState.configReady) container.moduleController.load()
                                        if (appsState.packageListFailed) container.appsController.load()
                                    },
                                    saveScope = viewModel.viewModelScope,
                                    onSave = container.driversController::saveDriverApps,
                                )
                            }
                        }
                    }
                    entry<Route.ThemeSettings> {
                        ThemeSettingsPage(
                            uiState = ThemeSettingsUiState.fromConfig(config),
                            actions = ThemeSettingsActions(
                                onBack = { navigator.pop() },
                                onThemeModeChange = container.moduleController::setThemeMode,
                                onEnableMonetChange = container.moduleController::setEnableMonet,
                                onEnableBlurChange = container.moduleController::setEnableBlur,
                                onEnableFloatingBottomBarChange =
                                    container.moduleController::setEnableFloatingBottomBar,
                                onEnableFloatingBottomBarBlurChange =
                                    container.moduleController::setEnableFloatingBottomBarBlur,
                                onNavigationBadgeChange =
                                    container.moduleController::setNavigationBadgeEnabled,
                                onPageScaleChange = container.moduleController::setPageScale,
                            ),
                            bottomPadding = navigationBarBottomPadding(),
                            enableBlur = config.enableBlur,
                        )
                    }
                    entry<Route.AppProfile> { key ->
                        val packageInfo = appsState.packages
                            .firstOrNull { it.packageName == key.packageName }
                            ?: return@entry
                        GlassMenuHost {
                            AppProfilePage(
                                state = AppProfileUiState(
                                    packageInfo = packageInfo,
                                    settings = container.moduleController.packageSettings(key.packageName),
                                    isTargeted = moduleState.config.targetPackages.contains(key.packageName),
                                    drivers = driversState.drivers,
                                ),
                                actions = AppProfileActions(
                                    onBack = { navigator.pop() },
                                    onSaveText = { before, settings ->
                                        container.moduleController.savePackageSettings(
                                            key.packageName,
                                            before,
                                            settings,
                                            inlineConflict = true,
                                        )
                                    },
                                    onToggleTarget = { enabled ->
                                        container.moduleController.toggleTargetPackage(
                                            key.packageName,
                                            enabled,
                                        )
                                    },
                                    onSelectDriver = { driverId ->
                                        container.driversController.setPackageDriver(key.packageName, driverId)
                                    },
                                    onLaunchApp = { container.packageActions.launch(key.packageName) },
                                    onForceStopApp = {
                                        container.packageActions.forceStop(key.packageName)
                                    },
                                    onRestartApp = { container.packageActions.restart(key.packageName) },
                                ),
                                bottomPadding = navigationBarBottomPadding(),
                                enableBlur = config.enableBlur,
                            )
                        }
                    }
                },
            )
        }
    }
}
