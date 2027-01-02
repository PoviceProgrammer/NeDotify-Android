package ru.nedotify.app.ui

import android.app.Activity
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chrisbanes.haze.*
import ru.nedotify.app.data.message
import ru.nedotify.app.data.Appearance
import ru.nedotify.app.data.CatalogAlbum
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.CatalogKind
import ru.nedotify.app.data.GestureSettings
import ru.nedotify.app.data.PlayerBackgroundStyle
import ru.nedotify.app.data.SearchSection
import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.BrandedPageInteraction
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.controls.BrandedField
import ru.nedotify.app.ui.style.controls.BrandedOutlinedButton
import ru.nedotify.app.ui.style.controls.LocalTopNotifications
import ru.nedotify.app.ui.style.controls.LocalTransferNotice
import ru.nedotify.app.ui.style.controls.TopNotificationHost
import ru.nedotify.app.ui.style.controls.TopNotificationLayer
import ru.nedotify.app.ui.style.controls.TopNotificationTimeout

/** The shell owns navigation and platform presentation, never domain state. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicApp(home:HomeViewModel,library:LibraryViewModel,search:SearchViewModel,
    downloads:DownloadsViewModel,settings:SettingsViewModel,profile:ProfileViewModel,
    lyrics:LyricsViewModel,connections:ConnectionsViewModel,transfers:TransfersViewModel,
    playback:PlaybackConnection,events:UiEvents,
    onImport:()->Unit,onScan:()->Unit,onExportBackup:()->Unit,onImportBackup:()->Unit,
    backupPickerOpen:Boolean=false,onImportDesktop:(String)->Unit={},onReopenWelcome:(()->Unit)?=null,
    modifier: Modifier = Modifier) {
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    val playerCustomization by settings.playerCustomization.collectAsStateWithLifecycle()
    val gestures by settings.gestureSettings.collectAsStateWithLifecycle()
    val dark=appearanceIsDark(appearance,isSystemInDarkTheme())
    val powerSave=rememberPowerSaveMode()
    var linkImportOpen by rememberSaveable { mutableStateOf(false) }
    val openLinkImport = { linkImportOpen = true }
    var encodedNavigation by rememberSaveable {mutableStateOf(encodeNavigation(AppNavigationState()))}
    val navigation=remember(encodedNavigation) {decodeNavigation(encodedNavigation).migrateLegacyProfile()}
    fun navigate(next:AppNavigationState) {encodedNavigation=encodeNavigation(next)}
    val destination=navigation.current
    val searchActive = navigation.selectedTab == RootTab.SEARCH
    DisposableEffect(search, searchActive) {
        search.onActive(searchActive)
        onDispose { search.onActive(false) }
    }
    val screenStates=rememberSaveableStateHolder()
    val requestedRoute by events.requestedRoute.collectAsStateWithLifecycle()
    LaunchedEffect(requestedRoute) {requestedRoute?.let {route->
        when (route) {
            "settings", "profile" -> navigate(navigation.openProfile())
            "search" -> navigate(navigation.openTabRoot(RootTab.SEARCH))
            "library" -> navigate(navigation.openTabRoot(RootTab.LIBRARY))
        }
        events.requestedRoute.compareAndSet(route,null)
    }}
    LaunchedEffect(destination) {
        when(destination.page) {
            AppPage.COLLECTION->library.openPlaylist(destination.itemId)
            AppPage.DOWNLOADS->library.setLibraryFilter("downloads")
            AppPage.LIBRARY,AppPage.LIBRARY_SECTION->library.setLibraryFilter(destination.filter.ifEmpty {"playlists"})
            else->Unit
        }
    }
    val visited=remember {mutableSetOf<String>()}
    val activeKeys=navigation.stacks.values.flatten().map {"${it.page}:${it.itemId}:${it.filter}"}.toSet()
    LaunchedEffect(activeKeys) {
        (visited-activeKeys).forEach {screenStates.removeState(it)}
        visited.retainAll(activeKeys)
    }
    val snack=remember {SnackbarHostState()}
    val queueRemovedMessage = androidx.compose.ui.res.stringResource(ru.nedotify.app.R.string.queue_removed_message)
    val queueRemovedUndo = androidx.compose.ui.res.stringResource(ru.nedotify.app.R.string.queue_removed_undo)
    LaunchedEffect(playback, snack, queueRemovedMessage, queueRemovedUndo) {
        playback.queueUndo.collectLatest { token ->
            if (token != null) {
                val result = snack.showSnackbar(queueRemovedMessage, queueRemovedUndo, duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) playback.undoQueueRemoval(token)
                playback.dismissQueueUndo(token)
            }
        }
    }
    val notices = remember(snack) { TopNotificationLayer(snack) }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, downloads) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            downloads.exportMessages.collect { snack.showSnackbar(it) }
        }
    }
    val playerOpen by rememberUpdatedState(navigation.playerOpen)
    LaunchedEffect(events, snack, playback) {
        events.messages.collect { message ->
            launch {
                if (!playerOpen || playback.playback.value.error != message) snack.showSnackbar(message)
            }
        }
    }
    LaunchedEffect(playback, snack) {
        combine(snapshotFlow { playerOpen to snack.currentSnackbarData },
            playback.playback.map { it.error }.distinctUntilChanged()) { (open, notice), error ->
            notice?.takeIf { open && it.visuals.message == error }
        }.filterNotNull().collect { it.dismiss() }
    }
    val reset by settings.preferenceReset.collectAsStateWithLifecycle()
    LaunchedEffect(reset) {reset?.let {snack.showSnackbar(it.message());settings.acknowledgePreferenceReset(it)}}
    var openedMixId by rememberSaveable { mutableStateOf<String?>(null) }
    val mixRoute by remember(home.discovery) {
        home.discovery.recommendation.map { rec ->
            MixRouteProjection(
                mixIds = rec.dailyMixes.mapTo(LinkedHashSet(rec.dailyMixes.size)) { it.id },
                hasContent = rec.dailyMixes.isNotEmpty() || rec.tracks.isNotEmpty() || rec.forYouCollections.isNotEmpty(),
                loading = rec.loading,
                hasError = rec.error != null,
            )
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(MixRouteProjection())
    var recommendationsLoaded by remember { mutableStateOf(mixRoute.hasContent) }
    var sawRecommendationsLoading by remember { mutableStateOf(mixRoute.loading) }
    LaunchedEffect(mixRoute.loading, mixRoute.hasError, mixRoute.hasContent) {
        if (mixRoute.loading) {
            sawRecommendationsLoading = true
        } else if (!mixRoute.hasError && (sawRecommendationsLoading || mixRoute.hasContent)) {
            recommendationsLoaded = true
        }
    }
    LaunchedEffect(recommendationsLoaded, mixRoute.loading, mixRoute.hasError, mixRoute.mixIds, openedMixId) {
        if (recommendationsLoaded && !mixRoute.loading && !mixRoute.hasError &&
            openedMixId != null && openedMixId !in mixRoute.mixIds
        ) {
            openedMixId = null
        }
    }
    val mixOpen = destination.page == AppPage.HOME && openedMixId != null && openedMixId in mixRoute.mixIds
    fun goBack() {
        val currentNavigation = decodeNavigation(encodedNavigation).migrateLegacyProfile()
        val current = currentNavigation.current
        if (!currentNavigation.playerOpen && current.filter == "smart" && current.itemId.isNotBlank()) {
            library.discovery.closeSmart()
        }
        navigate(musicAppBackTarget(currentNavigation))
    }
    var newPlaylist by rememberSaveable {mutableStateOf(false)}
    var name by rememberSaveable {mutableStateOf("")}
    var librarySearchOpen by rememberSaveable { mutableStateOf(false) }
    var librarySearchQuery by rememberSaveable { mutableStateOf("") }
    val libraryRootOpen = destination.page == AppPage.LIBRARY && destination.filter.isBlank()
    BackHandler(!navigation.playerOpen && libraryRootOpen && librarySearchOpen) {
        librarySearchOpen = false
        librarySearchQuery = ""
    }
    val haze=remember {HazeState()}
    val openLibrary:(String)->Unit={filter->
        if(filter=="smart" && destination.filter!="smart")library.discovery.closeSmart()
        navigate(navigation.openLibrarySection(filter))
    }
    val openPlaylist:(String)->Unit={id->
        library.openPlaylist(id)
        navigate(navigation.open(AppDestination(AppPage.COLLECTION,id)))
    }
    val openSmartPlaylist: (String) -> Unit = { id ->
        library.discovery.openSmart(id)
        navigate(navigation.open(AppDestination(AppPage.LIBRARY_SECTION, id, "smart")))
    }
    val hasCurrentTrack by remember(playback) {
        playback.playback.map { it.id.isNotBlank() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(false)
    var playerTab by rememberSaveable {mutableIntStateOf(0)}
    val artistRoute = !navigation.playerOpen && destination.page == AppPage.ARTIST
    val soundProfileRoute = !navigation.playerOpen &&
        destination.page == AppPage.PROFILE_SECTION && destination.filter == ProfileSection.YOUR_SOUND.name
    val darkImmersionRoute = artistRoute || soundProfileRoute
    val darkPlayerRoute = navigation.playerOpen &&
        (playerTab == 2 || playerCustomization.backgroundStyle.usesDarkBackdrop(dark))
    val statusBarEntries = remember { mutableStateMapOf<Any, Pair<String, Boolean>>() }
    val reportStatusBar: (Any, String, Boolean) -> Unit = remember {
        { owner, routeKey, isDark ->
            val entry = routeKey to isDark
            if (statusBarEntries[owner] != entry) statusBarEntries[owner] = entry
        }
    }
    val clearStatusBar: (Any) -> Unit = remember {
        { owner -> statusBarEntries.remove(owner) }
    }
    val currentStatusBarKey = statusBarRouteKey(destination, openedMixId.takeIf { mixOpen })
    val playlistDarkStatus = !navigation.playerOpen &&
        statusBarEntries.values.any { (key, isDark) -> key == currentStatusBarKey && isDark }
    val view = LocalView.current
    LaunchedEffect(view, dark, darkImmersionRoute, darkPlayerRoute, playlistDarkStatus) {
        val activity = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull() ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(activity.window, view)
        controller.isAppearanceLightStatusBars = !dark && !darkImmersionRoute && !darkPlayerRoute && !playlistDarkStatus
        controller.isAppearanceLightNavigationBars = !dark && !darkImmersionRoute && !darkPlayerRoute
    }
    MusicAppTheme(playback, appearance, dark || darkImmersionRoute, powerSave) {
        TopNotificationTimeout(snack)
        val transferNotice = playlistTransferNotice(connections)
        CompositionLocalProvider(LocalBackdrop provides haze,LocalGlass provides appearance.glass,
            LocalOffline provides appearance.offline,LocalPowerSave provides powerSave,
            LocalGestureSettings provides gestures,
            LocalTopNotifications provides notices,
            LocalTransferNotice provides transferNotice.takeUnless { linkImportOpen }) {
            SharedTransitionLayout(modifier.fillMaxSize()) {
                val playerMotion = this
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val screenCapabilities = rememberDeviceScreenCapabilities(maxWidth.value.toInt(), maxHeight.value.toInt())
                    val preferredDock = DockPlacement.fromId(appearance.dockPlacement)
                    val activeDock = effectiveDockPlacement(preferredDock, screenCapabilities, appearance.dockOnInnerScreen)
                    val showDockSetting = shouldShowDockSetting(screenCapabilities, preferredDock, appearance.dockOnInnerScreen)
                    val showInnerScreenToggle = shouldShowInnerScreenDockSetting(screenCapabilities, appearance.dockOnInnerScreen)
                    val screenRole = currentDisplayScreenRole(screenCapabilities)
                    val wideScreenNow = isWideScreenForDock(screenCapabilities)
                    val playerOverlay = navigation.playerOpen
                    val frostedPlayer = true
                    val reducedMotion = LocalReduceMotion.current
                    val routes = navigation.showPlayer(false)
                    val routeTransition = remember { SeekableTransitionState(routes) }
                    val routeSettle = remember(routeTransition) { mutableStateOf<Job?>(null) }
                    val pageMotion = rememberLiquidBackTransition(routes, musicAppBackTarget(routes),
                        enabled = !playerOverlay && !mixOpen && !(libraryRootOpen && librarySearchOpen),
                        label = "app-page", state = routeTransition, settleJob = routeSettle, onBack = ::goBack)
                    val playerBackPreviewing = remember { mutableStateOf(false) }
                    val playerVisibility = rememberLiquidBackTransition(playerOverlay, false,
                        enabled = playerTab == 0, label = "player-overlay",
                        previewing = playerBackPreviewing, onBack = ::goBack)
                    LaunchedEffect(playerVisibility.isRunning, playerVisibility.currentState, playerVisibility.targetState) {
                        if (!playerVisibility.isRunning && playerVisibility.currentState == playerVisibility.targetState) {
                            playerBackPreviewing.value = false
                        }
                    }

                    val onOpenPlayer:()->Unit={navigate(navigation.showPlayer())}
                    val homeTopBackdropHost = remember { TopBackdropHost() }
                    val showHomeTopOverlay = !playerOverlay && !pageMotion.isRunning &&
                        LocalUiStyle.current == UiStyle.Branded &&
                        destination.page == AppPage.HOME && !mixOpen
                    SideEffect { homeTopBackdropHost.active = showHomeTopOverlay }
                    CompositionLocalProvider(
                        LocalChromeContentVisible provides !playerOverlay,
                        LocalTopBackdropHost provides homeTopBackdropHost,
                    ) {
                    LiquidAppChrome(navigation.selectedTab,
                        showHeader = false,
                        settingsSelected=destination.page.isBrandedProfile,
                        onSettings={navigate(navigation.openProfile())},
                        performanceMode=reducedMotion,
                        collapseOnScroll = hasCurrentTrack,
                        scrollCollapseKey = destination to openedMixId.takeIf { mixOpen },
                        applyTopInset = false,
                        miniPlayerGap = 0.dp,
                        navigationMotion = pageMotion,
                        dockPlacement = activeDock,
                        swapDockBars = appearance.swapDockBars,
                        topOverlay = {
                            val fractionProvider = homeTopBackdropHost.provider
                            if (showHomeTopOverlay && fractionProvider != null) {
                                val backdrop = LocalChromeBackdrop.current
                                val glassStyle = LocalGlassStyle.current
                                val blurOk = backdrop != null && LocalGlass.current && glassStyle.enabled &&
                                    glassStyle.tier != "none" && !LocalPowerSave.current
                                val topInset = chromeTopPadding()
                                BrandedHomeHeaderBackdrop(
                                    collapseFraction = fractionProvider,
                                    hazeState = if (blurOk) backdrop!!.state else null,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(top = topInset),
                                )
                                BrandedHomeHeader(
                                    gutter = homeTopBackdropHost.gutter,
                                    collapseFraction = fractionProvider,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(top = topInset),
                                    offline = homeTopBackdropHost.offline,
                                )
                            }
                        },
                        onTab={navigate(navigation.selectChromeTab(it))},
                        modifier=if(playerOverlay)Modifier.semantics { hideFromAccessibility() } else Modifier,
                        miniPlayer={
                            MiniPlayerHost(playback,library,settings,onOpenPlayer,
                                onQueue={playerTab=1;onOpenPlayer()},playerVisibility=playerVisibility,
                                sharedMotion=playerMotion,playerBackPreviewing=playerBackPreviewing,
                                scrubEnabled=appearance.miniPlayerScrub)
                        },
                    ) {
                        BrandedPageInteraction {
                            val pageModifier = Modifier.fillMaxSize().swipeAppTabs(routes, routeTransition,
                                enabled = !playerOverlay && !linkImportOpen && !newPlaylist && !mixOpen &&
                                    navigation.current.page != AppPage.PROFILE_MONTHLY &&
                                    navigation.current.page != AppPage.ARTIST &&
                                    !(libraryRootOpen && librarySearchOpen),
                                settleJob = routeSettle, onNavigate = ::navigate)
                            pageMotion.LiquidSwap(routes, pageModifier, direction = ::chromeNavigationDirection,
                                contentKey = { it.current }, motion = ::chromeNavigationMotion) { pageNavigation ->
                                val destination = pageNavigation.current
                                val key="${destination.page}:${destination.itemId}:${destination.filter}"
                                SideEffect {visited.add(key)}
                                val branded = LocalUiStyle.current == UiStyle.Branded
                                val isSoundProfile = destination.page == AppPage.PROFILE_SECTION &&
                                    destination.filter == ProfileSection.YOUR_SOUND.name
                                val edgeToEdgeTop = isSoundProfile || (branded && (
                                    destination.page == AppPage.HOME ||
                                    destination.page == AppPage.COLLECTION ||
                                    destination.page == AppPage.DOWNLOADS ||
                                    (destination.page == AppPage.LIBRARY_SECTION && (
                                        LibraryTrackCollection.forFilter(destination.filter) != null ||
                                        (destination.filter == "smart" && destination.itemId.isNotBlank())
                                    ))
                                ))
                                LiquidRouteScene(
                                    modifier = if (edgeToEdgeTop) Modifier else Modifier.padding(top = chromeTopPadding()),
                                    header = {
                                    val isHome = destination.page == AppPage.HOME
                                    val canSearch = destination.page == AppPage.LIBRARY && destination.filter.isBlank()
                                    val showHeader = destination.hasChromeHeader &&
                                        !(isHome && (mixOpen || LocalUiStyle.current == UiStyle.Branded))
                                    LiquidReveal(showHeader) {
                                        LiquidChromeHeader(destination.chromeTitle, WindowInsets(0, 0, 0, 0),
                                            destination.hasChromeBack, ::goBack,
                                            onSearch = if (canSearch) ({
                                                librarySearchOpen = !librarySearchOpen
                                                if (!librarySearchOpen) librarySearchQuery = ""
                                            }) else null,
                                            searchActive = librarySearchOpen,
                                            searchContentDescription = if (librarySearchOpen) "Закрыть поиск по библиотеке" else "Поиск по библиотеке",
                                            compactHeader = destination.page.isBrandedProfile,
                                            centerTitle = destination.page == AppPage.PROFILE_SECTION &&
                                                destination.filter in setOf(ProfileSection.PLAYBACK.name, ProfileSection.AUDIO.name, ProfileSection.GESTURES.name),
                                            trailing = if (destination.page == AppPage.PROFILE_SECTION && destination.filter == ProfileSection.GESTURES.name) {
                                                { GestureSettingsMenu(gestures != GestureSettings(), settings::resetGestures) }
                                            } else null)
                                    }
                                }) {
                                    val pageStatusBarKey = statusBarRouteKey(
                                        destination,
                                        openedMixId.takeIf { destination.page == AppPage.HOME && it != null && it in mixRoute.mixIds },
                                    )
                                    val statusBarHost = remember(pageStatusBarKey) {
                                        RouteStatusBarHost(pageStatusBarKey, reportStatusBar, clearStatusBar)
                                    }
                                    CompositionLocalProvider(
                                        LocalLibraryGestureSurface provides
                                            (destination.isLibrarySection || destination.page == AppPage.LIBRARY || destination.page == AppPage.COLLECTION),
                                        LocalRouteStatusBar provides statusBarHost,
                                    ) {
                                    screenStates.SaveableStateProvider(key) {
                                        when(destination.page) {
                                            AppPage.HOME -> HomeScreen(home, library, downloads, playback, onImport,
                                                { navigate(navigation.openTabRoot(RootTab.SEARCH)) }, openLibrary, openPlaylist,
                                                onOpenPlayer, artworkBackground = appearance.background,
                                                handleBack = !playerOverlay && navigation.current == destination,
                                                openedMixId = openedMixId, onMixChange = { openedMixId = it },
                                                playlistOwner = profile.profile.collectAsStateWithLifecycle().value.name,
                                                onOpenArtist = { key -> navigate(navigation.open(AppDestination(AppPage.ARTIST, key.toString()))) },
                                                onOpenAlbum = { key -> navigate(navigation.open(AppDestination(AppPage.ALBUM, key.toString()))) },
                                                onOpenWaveTuning = { navigate(navigation.open(ProfileSection.YOUR_SOUND.destination())) },
                                                onOpenWaveBlocked = { navigate(navigation.open(ProfileSection.WAVE_BLOCKED.destination())) },
                                                homeVisible = !playerOverlay && !mixOpen && navigation.current == destination)
                                            AppPage.SEARCH, AppPage.SEARCH_RESULTS -> SearchScreen(search, library, downloads, playback,
                                                section = if (destination.page == AppPage.SEARCH_RESULTS) SearchSection.valueOf(destination.filter) else null,
                                                onShowMore = { navigate(navigation.open(AppDestination(AppPage.SEARCH_RESULTS, filter = it.name))) },
                                                onOpenPlayer = onOpenPlayer,
                                                onOpenPlaylist = { hit ->
                                                    val url = hit.url
                                                    when {
                                                        url != null -> {
                                                            connections.previewSearchPlaylist(hit.source, url)
                                                            openLinkImport()
                                                        }
                                                        hit.smart -> openSmartPlaylist(hit.id)
                                                        else -> openPlaylist(hit.id)
                                                    }
                                                },
                                                onOpen = { hit ->
                                                    val page = if (hit is CatalogAlbum) AppPage.ALBUM else AppPage.ARTIST
                                                    navigate(navigation.open(AppDestination(page, hit.key.toString())))
                                                })
                                            AppPage.ARTIST -> CatalogKey.parse(destination.itemId, CatalogKind.ARTIST)?.let { id ->
                                                ArtistScreen(id, search, library, downloads, playback,
                                                    active = !playerOverlay && navigation.current == destination, onBack = ::goBack) { album ->
                                                    navigate(navigation.open(AppDestination(AppPage.ALBUM, album.toString())))
                                                }
                                            }
                                            AppPage.ALBUM -> CatalogKey.parse(destination.itemId, CatalogKind.ALBUM)?.let { id ->
                                                AlbumScreen(id, search, library, downloads, playback,
                                                    onSearch = { navigate(navigation.openTabRoot(RootTab.SEARCH)) }) { artist ->
                                                    navigate(navigation.open(AppDestination(AppPage.ARTIST, artist.toString())))
                                                }
                                            }
                                            AppPage.LIBRARY,AppPage.LIBRARY_SECTION,AppPage.COLLECTION,AppPage.DOWNLOADS->
                                                if (destination.page == AppPage.LIBRARY && destination.filter.isBlank()) {
                                                    val playlists by library.playlists.collectAsStateWithLifecycle()
                                                    val covers by library.playlistCovers.collectAsStateWithLifecycle()
                                                    val summaries by library.playlistAvailabilitySummaries.collectAsStateWithLifecycle()
                                                    val cards = remember(playlists, covers, summaries) {
                                                        playlists.map {
                                                            val summary = summaries[it.playlist.id]
                                                            LiquidPlaylistCard(it.playlist.id, it.playlist.name, it.count,
                                                                covers[it.playlist.id].orEmpty(),
                                                                unavailableCount = summary?.unavailableCount ?: 0,
                                                                offlineCount = summary?.offlineCount ?: 0)
                                                        }
                                                    }
                                                    val searchTracks = if (librarySearchOpen) {
                                                        library.tracks.collectAsStateWithLifecycle().value
                                                    } else emptyList()
                                                    val searchSmart = if (librarySearchOpen) {
                                                        library.discovery.smartPlaylists.collectAsStateWithLifecycle().value
                                                    } else emptyList()
                                                    WithTrackRowSources(library, downloads, playback) {
                                                        LibraryOverview(
                                                            onSection = openLibrary,
                                                            playlists = cards,
                                                            onOpenPlaylist = openPlaylist,
                                                            onCreate = { newPlaylist = true },
                                                            header = { LibrarySetupProgress(transfers, connections) },
                                                            onImportPlaylists = openLinkImport,
                                                            onPlayPlaylist = library::playPlaylist,
                                                            onRenamePlaylist = library::renamePlaylist,
                                                            onDeletePlaylist = library::deletePlaylist,
                                                            searchOpen = librarySearchOpen,
                                                            focusSearch = destination == navigation.current,
                                                            searchQuery = librarySearchQuery,
                                                            onSearchQueryChange = { librarySearchQuery = it.take(120) },
                                                            onCloseSearch = {
                                                                librarySearchOpen = false
                                                                librarySearchQuery = ""
                                                            },
                                                            libraryTracks = searchTracks,
                                                            smartPlaylists = searchSmart,
                                                            onOpenSmartPlaylist = openSmartPlaylist,
                                                            onPlayTrack = playback::play,
                                                            trackRow = { track, queue ->
                                                                LibraryTrackRow(track, library, downloads, playback, queue, allowDelete = true)
                                                            },
                                                        )
                                                    }
                                                } else LibraryScreen(library,downloads,playback,onImport,{newPlaylist=true},openPlaylist,onFilter=openLibrary,onBack=::goBack,destination=destination,
                                                    onOpenSmartPlaylist = openSmartPlaylist,
                                                    destinationActive = destination == navigation.current,
                                                    restoreScroll = !playerOverlay && destination == navigation.current,
                                                    artworkBackground = appearance.background,
                                                    playlistHeader = {
                                                        LibrarySetupProgress(transfers, connections)
                                                        BrandedOutlinedButton(openLinkImport, Modifier.fillMaxWidth()) { Text("Импорт плейлистов") }
                                                    })
                                            AppPage.PROFILE, AppPage.SETTINGS, AppPage.PROFILE_HOME -> BrandedProfileScreen(
                                                profile, onSection = { navigate(navigation.open(it.destination())) },
                                                onStats = { navigate(navigation.open(AppDestination(AppPage.PROFILE_STATS))) },
                                                onMonthly = { navigate(navigation.open(AppDestination(AppPage.PROFILE_MONTHLY))) },
                                            )
                                            AppPage.PROFILE_STATS -> ListeningStatsScreen(profile, library, downloads, playback, openLibrary,
                                                onAnnual = { navigate(navigation.open(AppDestination(AppPage.PROFILE_ANNUAL))) },
                                                onMonthly = { navigate(navigation.open(AppDestination(AppPage.PROFILE_MONTHLY))) })
                                            AppPage.PROFILE_ANNUAL -> AnnualListeningScreen(profile)
                                            AppPage.PROFILE_MONTHLY -> MonthlyListeningScreen(profile)
                                            AppPage.PROFILE_SECTION -> ProfileSettingsScreen(
                                                ProfileSection.valueOf(destination.filter), settings, connections, transfers, downloads, search,
                                                onImport, onScan, onExportBackup, onImportBackup, backupPickerOpen, onImportDesktop, onReopenWelcome,
                                                onLicenses = { navigate(navigation.open(AppDestination(AppPage.PROFILE_LICENSES))) },
                                                library = library,
                                                onOpenPlaylist = openPlaylist,
                                                onBackFromImport = { navigate(navigation.back()) },
                                                profile = profile,
                                                playback = playback,
                                                onBack = ::goBack,
                                                onOpenArtist = { key -> navigate(navigation.open(AppDestination(AppPage.ARTIST, key.toString()))) },
                                                showDockSetting = showDockSetting,
                                                showInnerScreenToggle = showInnerScreenToggle,
                                                screenRole = screenRole,
                                                wideScreenNow = wideScreenNow,
                                            )
                                            AppPage.PROFILE_LICENSES -> ProfileLicensesScreen()
                                        }
                                    }
                                    }
                                }
                            }
                        }
                    }
                    }
                    val playerOrigin=TransformOrigin(.5f,.95f)
                    playerVisibility.AnimatedVisibility(visible = { it }, modifier = Modifier.fillMaxSize(),
                        enter = if (reducedMotion) EnterTransition.None else slideInVertically(tween(PLAYER_OPEN_MILLIS, easing = PlayerOpenEase)) { it / 8 } +
                            scaleIn(tween(PLAYER_OPEN_MILLIS, easing = PlayerOpenEase), initialScale = .97f, transformOrigin = playerOrigin) +
                            fadeIn(tween(PLAYER_ENTER_FADE_MILLIS, easing = PlayerOpenEase)),
                        exit = if (reducedMotion) ExitTransition.None else slideOutVertically(tween(PLAYER_CLOSE_MILLIS, easing = LiquidEase)) { it / 8 } +
                            fadeOut(tween(PLAYER_EXIT_FADE_MILLIS, easing = LiquidEase))) {
                        val playerArtwork by remember(playback) {
                            playback.playback.map { it.artwork }.distinctUntilChanged()
                        }.collectAsStateWithLifecycle("")
                        val isActivelyPlaying by remember(playback) {
                            playback.playback.map { it.playing && !it.buffering }.distinctUntilChanged()
                        }.collectAsStateWithLifecycle(false)
                        val playerAtmosphere = rememberCoverAtmosphere(
                            playerArtwork.takeIf {
                                !powerSave && playerCustomization.backgroundStyle != PlayerBackgroundStyle.NONE
                            }.orEmpty(),
                            appearance.offline, retainWhileLoading = frostedPlayer,
                        )
                        val expandedMotion = remember(playerMotion, this, playerVisibility.targetState) {
                            PlayerSharedMotion(playerMotion, this, playerVisibility.targetState)
                        }.takeUnless { playerBackPreviewing.value }
                        NeDotifyTheme(appearance,dark,null) {
                            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                                awaitPointerEventScope { while (true) awaitPointerEvent() }
                            }) {
                                PlayerAtmosphere(
                                    atmosphere = playerAtmosphere,
                                    enabled = playerCustomization.backgroundStyle != PlayerBackgroundStyle.NONE,
                                    frosted = frostedPlayer,
                                    dark = dark,
                                    backgroundStyle = playerCustomization.backgroundStyle,
                                    playing = playerOverlay && playerTab == 0 && isActivelyPlaying,
                                ) {
                                    Scaffold(containerColor = Color.Transparent,
                                        contentColor = MaterialTheme.colorScheme.onBackground,
                                        contentWindowInsets = WindowInsets.safeDrawing) { padding ->
                                        Box(Modifier.fillMaxSize()) {
                                            CompositionLocalProvider(LocalPlayerSharedMotion provides expandedMotion) {
                                                PlayerScreen(playback, library, lyrics, settings, playerTab, { playerTab = it },
                                                    onClose = { navigate(navigation.showPlayer(false)) }, handleBack = playerOverlay,
                                                    findArtist = search::artistKeyForTrack, contentInsets = padding, downloads = downloads,
                                                    onOpenArtist = { artist ->
                                                        navigate(navigation.open(AppDestination(AppPage.ARTIST, artist.toString())).showPlayer(false))
                                                    },
                                                    onOpenPlayerSettings = {
                                                        navigate(navigation.showPlayer(false).openProfile().open(ProfileSection.PLAYER.destination()))
                                                    })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if(newPlaylist)LiquidAlertDialog(onDismissRequest={name="";newPlaylist=false},title={Text("Новый плейлист")},
                        text={BrandedField(name,{name=it.take(120)},label={Text("Название")},singleLine=true)},
                        confirmButton={WindowAction({library.createPlaylist(name);name="";newPlaylist=false},enabled=name.isNotBlank(), closeOnClick = true){Text("Создать")}},
                        dismissButton={WindowAction({name="";newPlaylist=false}){Text("Отмена")}})
                    BackupPreviewHost(transfers)
                    CatalogBrowserHost(connections)
                    if (linkImportOpen) PlaylistLinkDialog(connections, onOpenPlaylist = openPlaylist) { linkImportOpen = false }
                    if (notices.dialogs.isEmpty()) TopNotificationHost(Modifier.align(Alignment.TopCenter))
                }
            }
        }
    }
}

/** Collects playback artwork for the dynamic accent only when that accent is selected. */
@Composable
private fun MusicAppTheme(
    playback: PlaybackConnection,
    appearance: Appearance,
    dark: Boolean,
    powerSave: Boolean,
    content: @Composable () -> Unit,
) {
    val artworkColor = if (appearance.accent == "track") {
        val artwork by remember(playback) {
            playback.playback.map { it.artwork }.distinctUntilChanged()
        }.collectAsStateWithLifecycle("")
        rememberCoverAtmosphere(artwork, appearance.offline, retainWhileLoading = true)?.accent
    } else {
        null
    }
    NeDotifyTheme(appearance, dark, artworkColor = artworkColor, powerSave = powerSave, content = content)
}

@Immutable
private data class MixRouteProjection(
    val mixIds: Set<String> = emptySet(),
    val hasContent: Boolean = false,
    val loading: Boolean = false,
    val hasError: Boolean = false,
)

internal class RouteStatusBarHost(
    val routeKey: String,
    val report: (owner: Any, routeKey: String, isDark: Boolean) -> Unit,
    val clear: (owner: Any) -> Unit,
)

internal val LocalRouteStatusBar = compositionLocalOf<RouteStatusBarHost?> { null }

private fun statusBarRouteKey(destination: AppDestination, mixId: String? = null): String =
    if (destination.page == AppPage.HOME && mixId != null) "${destination.page}:mix:$mixId"
    else "${destination.page}:${destination.itemId}:${destination.filter}"

private fun musicAppBackTarget(navigation: AppNavigationState): AppNavigationState =
    if (!navigation.playerOpen && navigation.current.page == AppPage.LIBRARY && navigation.current.filter.isNotBlank())
        navigation.openTabRoot(RootTab.LIBRARY) else navigation.back()

private val AppDestination.isLibrarySection: Boolean
    get() = page == AppPage.LIBRARY_SECTION || page == AppPage.DOWNLOADS || page == AppPage.LIBRARY && filter.isNotBlank()

private val AppDestination.hasChromeHeader: Boolean
    get() = page !in setOf(AppPage.COLLECTION, AppPage.ARTIST) &&
        !(page == AppPage.PROFILE_SECTION && filter in setOf(
            ProfileSection.YOUR_SOUND.name,
            ProfileSection.STORAGE.name,
            ProfileSection.APPEARANCE.name,
            ProfileSection.PLAYER.name,
            ProfileSection.MINI_PLAYER.name,
        )) &&
        !(isLibrarySection &&
        (page == AppPage.DOWNLOADS || LibraryTrackCollection.forFilter(filter) != null || filter in setOf("playlists", "smart")))

private val AppDestination.hasChromeBack: Boolean
    get() = isLibrarySection || page in setOf(AppPage.ALBUM, AppPage.SEARCH_RESULTS,
        AppPage.PROFILE_SECTION, AppPage.PROFILE_STATS, AppPage.PROFILE_ANNUAL, AppPage.PROFILE_MONTHLY, AppPage.PROFILE_LICENSES)

private val AppDestination.chromeTitle: String
    get() = when (page) {
        AppPage.SEARCH -> "Поиск"
        AppPage.SEARCH_RESULTS -> SearchSection.valueOf(filter).label
        AppPage.ALBUM -> "Альбом"
        AppPage.PROFILE, AppPage.SETTINGS, AppPage.PROFILE_HOME -> "Профиль"
        AppPage.PROFILE_STATS -> "Статистика прослушивания"
        AppPage.PROFILE_ANNUAL -> "Итоги года"
        AppPage.PROFILE_MONTHLY -> "Итоги месяца"
        AppPage.PROFILE_SECTION -> ProfileSection.valueOf(filter).title
        AppPage.PROFILE_LICENSES -> "Лицензии"
        AppPage.LIBRARY, AppPage.LIBRARY_SECTION -> librarySectionTitle(filter)
        AppPage.DOWNLOADS -> librarySectionTitle("downloads")
        else -> "NeDotify"
    }

@Composable
internal fun PlayerAtmosphere(
    atmosphere: CoverAtmosphere?,
    enabled: Boolean,
    frosted: Boolean,
    dark: Boolean,
    backgroundStyle: PlayerBackgroundStyle = PlayerBackgroundStyle.COVER,
    playing: Boolean = false,
    renderer: PlayerBackgroundRenderer = LocalPlayerBackgroundRenderer.current,
    content: @Composable () -> Unit,
) {
    val backdrop=remember {HazeState()}
    val effectiveStyle = if (enabled) backgroundStyle else PlayerBackgroundStyle.NONE
    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        if (frosted) {
            renderer.Render(
                input = PlayerBackgroundInput(
                    style = effectiveStyle,
                    atmosphere = atmosphere.takeIf { enabled },
                    dark = dark,
                    reducedMotion = LocalReduceMotion.current,
                    powerSave = LocalPowerSave.current,
                    glassEnabled = LocalGlass.current,
                    extraBlurPx = LocalGlassStyle.current.backgroundBlurPx,
                    playing = playing,
                ),
                backdropModifier = Modifier,
                content = content,
            )
        } else {
            Box(Modifier.fillMaxSize()) {
                LiquidBackdrop(
                    atmosphere,
                    Modifier.fillMaxSize(),
                    enabled = enabled,
                    prominentArtwork = true,
                )
                content()
            }
        }
    }
}

@Composable
private fun MiniPlayerHost(playback:PlaybackConnection,library:LibraryViewModel,settings:SettingsViewModel,onOpen:()->Unit,onQueue:()->Unit,
    playerVisibility:Transition<Boolean>,sharedMotion:SharedTransitionScope,playerBackPreviewing:State<Boolean>,
    scrubEnabled:Boolean=true) {
    val now by playback.playback.collectAsStateWithLifecycle()
    val config by settings.miniPlayerConfig.collectAsStateWithLifecycle()
    var lastTrack by remember {mutableStateOf(now)}
    SideEffect {if(now.id.isNotBlank())lastTrack=now}
    val reducedMotion = LocalReduceMotion.current
    val vertical = LocalVerticalMiniPlayer.current
    val swapped = LocalSwapDockBars.current
    AnimatedVisibility(now.id.isNotBlank(),
        modifier = if (vertical) Modifier.fillMaxSize() else Modifier,
        enter = if (reducedMotion) EnterTransition.None else
            expandVertically(tween(MINI_PLAYER_SHOW_MILLIS, easing = LiquidEase), expandFrom = Alignment.Bottom) +
                fadeIn(tween(MINI_PLAYER_SHOW_FADE_MILLIS, easing = LiquidEase)),
        exit = if (reducedMotion) ExitTransition.None else
            shrinkVertically(tween(MINI_PLAYER_HIDE_MILLIS, easing = LiquidEase), shrinkTowards = Alignment.Bottom) +
                fadeOut(tween(MINI_PLAYER_HIDE_FADE_MILLIS, easing = LiquidEase))) {
        // The 6dp gap belongs to the animated height; LiquidAppChrome gets miniPlayerGap = 0.dp here.
        playerVisibility.AnimatedVisibility(visible = { !it },
            modifier = if (vertical) Modifier.fillMaxSize() else Modifier,
            enter = if (reducedMotion) EnterTransition.None else fadeIn(tween(PLAYER_CLOSE_MILLIS, easing = LiquidEase)),
            exit = if (reducedMotion) ExitTransition.None else fadeOut(tween(PLAYER_OPEN_MILLIS, easing = PlayerOpenEase))) {
            val miniVisibility = this
            val miniMotion = remember(sharedMotion, miniVisibility, playerVisibility.targetState) {
                PlayerSharedMotion(sharedMotion, miniVisibility, playerVisibility.targetState)
            }.takeUnless { playerBackPreviewing.value }
            val shown = if (now.id.isBlank()) lastTrack else now
            val active by remember(library, shown.id) {
                library.trackIndex.map { it[shown.id] }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(null)
            val track = active?.takeIf { it.id == shown.id }
            if (vertical) {
                Box(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalPlayerSharedMotion provides miniMotion) {
                        MiniPlayer(playback, shown, track?.favorite == true, onOpen, playback::toggle,
                            track?.let { { library.favorite(it) } }, onQueue, config, scrubEnabled = scrubEnabled)
                    }
                }
            } else {
                Column {
                    if (swapped) Spacer(Modifier.height(6.dp))
                    CompositionLocalProvider(LocalPlayerSharedMotion provides miniMotion) {
                        MiniPlayer(playback, shown, track?.favorite == true, onOpen, playback::toggle,
                            track?.let { { library.favorite(it) } }, onQueue, config, scrubEnabled = scrubEnabled)
                    }
                    if (!swapped) Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

@Composable
private fun BackupPreviewHost(transfers:TransfersViewModel) {
    val preview by transfers.backupPreview.collectAsStateWithLifecycle()
    val busy by transfers.backupBusy.collectAsStateWithLifecycle()
    val status by transfers.backupStatus.collectAsStateWithLifecycle()
    val error by transfers.backupError.collectAsStateWithLifecycle()
    val notice by transfers.backupNotice.collectAsStateWithLifecycle()
    preview?.let {BackupImportDialog(it,busy,status,error,transfers::restoreBackup,transfers::dismissBackupPreview,notice)}
}

@Composable
private fun CatalogBrowserHost(connections:ConnectionsViewModel) {
    val catalog by connections.catalog.collectAsStateWithLifecycle()
    CatalogBrowser(catalog,connections::catalogQuery,connections::catalogSearch,connections::catalogPlaylists,connections::catalogLiked,
        connections::catalogPlaylist,connections::playCatalogTrack,connections::importCatalog,connections::dismissCatalog,
        connections::pauseCatalogImport,connections::resumeCatalogImport,connections::discardCatalogImport)
}
