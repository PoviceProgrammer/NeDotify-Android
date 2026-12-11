package ru.nedotify.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chrisbanes.haze.*
import ru.nedotify.app.data.message
import ru.nedotify.app.data.CatalogAlbum
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.CatalogKind
import ru.nedotify.app.data.SearchSection
import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.BrandedPageInteraction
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
    val notices = remember(snack) { TopNotificationLayer(snack) }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, downloads) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            downloads.exportMessages.collect { snack.showSnackbar(it) }
        }
    }
    val playerOpen by rememberUpdatedState(navigation.playerOpen)
    LaunchedEffect(events, snack, playback) {
        events.message.filterNotNull().collect { message ->
            launch {
                if (!playerOpen || playback.playback.value.error != message) snack.showSnackbar(message)
            }
            events.acknowledgeMessage(message)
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
    val dailyMixes by home.discovery.recommendation.collectAsStateWithLifecycle()
    val mixOpen=destination.page==AppPage.HOME && dailyMixes.dailyMixes.any {it.id==openedMixId}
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
    val currentArtwork by remember(playback) {
        playback.playback.map { it.artwork }.distinctUntilChanged()
    }.collectAsStateWithLifecycle("")
    val hasCurrentTrack by remember(playback) {
        playback.playback.map { it.id.isNotBlank() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(false)
    var playerTab by rememberSaveable {mutableIntStateOf(0)}
    NeDotifyTheme(appearance, dark, artworkColor = null) {
        TopNotificationTimeout(snack)
        val transferNotice = playlistTransferNotice(connections)
        CompositionLocalProvider(LocalBackdrop provides haze,LocalGlass provides appearance.glass,
            LocalOffline provides appearance.offline,LocalPowerSave provides powerSave,
            LocalTopNotifications provides notices,
            LocalTransferNotice provides transferNotice.takeUnless { linkImportOpen }) {
            SharedTransitionLayout(modifier.fillMaxSize()) {
                val playerMotion = this
                Box(Modifier.fillMaxSize()) {
                    val playerOverlay = navigation.playerOpen
                    val frostedPlayer = true
                    val reducedMotion = LocalReduceMotion.current
                    val routes = navigation.showPlayer(false)
                    val routeTransition = remember { SeekableTransitionState(routes) }
                    val pageMotion = rememberLiquidBackTransition(routes, musicAppBackTarget(routes),
                        enabled = !playerOverlay && !mixOpen && !(libraryRootOpen && librarySearchOpen),
                        label = "app-page", state = routeTransition, onBack = ::goBack)
                    val switchingTabs = pageMotion.currentState.chromeSectionIndex != pageMotion.targetState.chromeSectionIndex
                    val playerVisibility = rememberLiquidBackTransition(playerOverlay, false,
                        enabled = playerTab == 0, label = "player-overlay", onBack = ::goBack)
                    val playerArtwork = currentArtwork.takeIf {
                        !powerSave && appearance.background
                    }.orEmpty()

                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).hazeSource(haze))
                    val onOpenPlayer:()->Unit={navigate(navigation.showPlayer())}
                    LiquidAppChrome(navigation.selectedTab,
                        settingsSelected=destination.page.isBrandedProfile,
                        onSettings={navigate(navigation.openProfile())},
                        performanceMode=reducedMotion,
                        switchingTabs=switchingTabs,
                        collapseOnScroll = hasCurrentTrack,
                        scrollCollapseKey = destination to openedMixId.takeIf { mixOpen },
                        onTab={navigate(navigation.selectChromeTab(it))},
                        modifier=if(playerOverlay)Modifier.semantics { hideFromAccessibility() } else Modifier,
                        miniPlayer={
                            MiniPlayerHost(playback,library,onOpenPlayer,
                                onQueue={playerTab=1;onOpenPlayer()},playerVisibility=playerVisibility,sharedMotion=playerMotion)
                        },
                        header = { insets ->
                            pageMotion.LiquidSwap(routes, Modifier.fillMaxWidth(), direction = ::chromeNavigationDirection,
                                contentKey = { it.current }, motion = ::chromeNavigationMotion, resize = true) { headerNavigation ->
                                val header = headerNavigation.current
                                val isHome = header.page == AppPage.HOME
                                val canSearch = header.page == AppPage.LIBRARY && header.filter.isBlank()
                                LiquidReveal(header.hasChromeHeader && !(isHome && mixOpen)) {
                                    LiquidChromeHeader(header.chromeTitle, insets, header.hasChromeBack, ::goBack,
                                        onSearch = if (canSearch) ({
                                            librarySearchOpen = !librarySearchOpen
                                            if (!librarySearchOpen) librarySearchQuery = ""
                                        }) else null,
                                        searchActive = librarySearchOpen,
                                        searchContentDescription = if (librarySearchOpen) "Закрыть поиск по библиотеке" else "Поиск по библиотеке",
                                        compactHeader = header.page.isBrandedProfile,
                                        homeHeader = isHome)
                                }
                            }
                        },
                    ) {
                        BrandedPageInteraction {
                        val pageModifier = Modifier.fillMaxSize().swipeAppTabs(routes, routeTransition,
                            enabled = !playerOverlay && !linkImportOpen && !newPlaylist && !mixOpen &&
                                navigation.current.page != AppPage.PROFILE_MONTHLY &&
                                !(libraryRootOpen && librarySearchOpen), onNavigate = ::navigate)
                        pageMotion.LiquidSwap(routes, pageModifier, direction = ::chromeNavigationDirection,
                            contentKey = { it.current }, motion = ::chromeNavigationMotion) { pageNavigation ->
                            val destination = pageNavigation.current
                            val key="${destination.page}:${destination.itemId}:${destination.filter}"
                            SideEffect {visited.add(key)}
                            screenStates.SaveableStateProvider(key) {
                                when(destination.page) {
                                    AppPage.HOME -> HomeScreen(home, library, downloads, playback, onImport,
                                        { navigate(navigation.openTabRoot(RootTab.SEARCH)) }, openLibrary, openPlaylist,
                                        onOpenPlayer, artworkBackground = appearance.background,
                                        handleBack = !playerOverlay && navigation.current == destination,
                                        openedMixId = openedMixId, onMixChange = { openedMixId = it },
                                        playlistOwner = profile.profile.collectAsStateWithLifecycle().value.name)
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
                                            onSearch = { navigate(navigation.openTabRoot(RootTab.SEARCH)) }) { album ->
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
                                            val cards = remember(playlists, covers) {
                                                playlists.map {
                                                    LiquidPlaylistCard(it.playlist.id, it.playlist.name, it.count,
                                                        covers[it.playlist.id].orEmpty())
                                                }
                                            }
                                            val searchTracks = if (librarySearchOpen) {
                                                library.tracks.collectAsStateWithLifecycle().value
                                            } else emptyList()
                                            val searchSmart = if (librarySearchOpen) {
                                                library.discovery.smartPlaylists.collectAsStateWithLifecycle().value
                                            } else emptyList()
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
                                    )
                                    AppPage.PROFILE_LICENSES -> ProfileLicensesScreen()
                                }
                            }
                        }
                        }
                    }
                    val playerOrigin=TransformOrigin(.5f,.95f)
                    playerVisibility.AnimatedVisibility(visible = { it }, modifier = Modifier.fillMaxSize(),
                        enter = if (reducedMotion) EnterTransition.None else slideInVertically(tween(300, easing = LiquidEase)) { it / 8 } +
                            scaleIn(tween(300, easing = LiquidEase), initialScale = .97f, transformOrigin = playerOrigin) + fadeIn(tween(220)),
                        exit = if (reducedMotion) ExitTransition.None else slideOutVertically(tween(220, easing = LiquidEase)) { it / 8 } +
                            fadeOut(tween(150))) {
                        val playerAtmosphere = rememberCoverAtmosphere(
                            playerArtwork, appearance.offline, retainWhileLoading = frostedPlayer,
                        )
                        val expandedMotion=PlayerSharedMotion(playerMotion,this)
                        NeDotifyTheme(appearance,dark,null) {
                            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                                awaitPointerEventScope { while (true) awaitPointerEvent() }
                            }) {
                                PlayerAtmosphere(playerAtmosphere, appearance.background, frostedPlayer, dark) {
                                    Scaffold(containerColor = Color.Transparent,
                                        contentColor = MaterialTheme.colorScheme.onBackground,
                                        contentWindowInsets = WindowInsets.safeDrawing) { padding ->
                                        Box(Modifier.fillMaxSize().padding(padding)) {
                                            CompositionLocalProvider(LocalPlayerSharedMotion provides expandedMotion) {
                                                PlayerScreen(playback, library, lyrics, settings, playerTab, { playerTab = it },
                                                    onClose = { navigate(navigation.showPlayer(false)) }, handleBack = playerOverlay,
                                                    findArtist = search::artistKeyForTrack,
                                                    onOpenArtist = { artist ->
                                                        navigate(navigation.open(AppDestination(AppPage.ARTIST, artist.toString())).showPlayer(false))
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

private fun musicAppBackTarget(navigation: AppNavigationState): AppNavigationState =
    if (!navigation.playerOpen && navigation.current.page == AppPage.LIBRARY && navigation.current.filter.isNotBlank())
        navigation.openTabRoot(RootTab.LIBRARY) else navigation.back()

private val AppDestination.isLibrarySection: Boolean
    get() = page == AppPage.LIBRARY_SECTION || page == AppPage.DOWNLOADS || page == AppPage.LIBRARY && filter.isNotBlank()

private val AppDestination.hasChromeHeader: Boolean
    get() = page != AppPage.COLLECTION && !(isLibrarySection &&
        (page == AppPage.DOWNLOADS || LibraryTrackCollection.forFilter(filter) != null || filter in setOf("playlists", "smart")))

private val AppDestination.hasChromeBack: Boolean
    get() = isLibrarySection || page in setOf(AppPage.ARTIST, AppPage.ALBUM, AppPage.SEARCH_RESULTS,
        AppPage.PROFILE_SECTION, AppPage.PROFILE_STATS, AppPage.PROFILE_ANNUAL, AppPage.PROFILE_MONTHLY, AppPage.PROFILE_LICENSES)

private val AppDestination.chromeTitle: String
    get() = when (page) {
        AppPage.SEARCH -> "Поиск"
        AppPage.SEARCH_RESULTS -> SearchSection.valueOf(filter).label
        AppPage.ARTIST -> "Артист"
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
    content: @Composable () -> Unit,
) {
    val backdrop=remember {HazeState()}
    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        if (frosted) {
            PlayerFrostBackdrop(
                artwork = atmosphere?.playerPalette.takeIf { enabled },
                dark = dark,
                backdropModifier = Modifier.hazeSource(backdrop),
                blurredArtwork = atmosphere?.blurred.takeIf { enabled },
                content = content,
            )
        } else {
            Box(Modifier.fillMaxSize()) {
                LiquidBackdrop(
                    atmosphere,
                    Modifier.fillMaxSize().hazeSource(backdrop),
                    enabled = enabled,
                    prominentArtwork = true,
                )
                content()
            }
        }
    }
}

@Composable
private fun MiniPlayerHost(playback:PlaybackConnection,library:LibraryViewModel,onOpen:()->Unit,onQueue:()->Unit,
    playerVisibility:Transition<Boolean>,sharedMotion:SharedTransitionScope) {
    val now by playback.playback.collectAsStateWithLifecycle()
    var lastTrack by remember {mutableStateOf(now)}
    SideEffect {if(now.id.isNotBlank())lastTrack=now}
    val reducedMotion = LocalReduceMotion.current
    AnimatedVisibility(now.id.isNotBlank(),
        enter = if (reducedMotion) EnterTransition.None else fadeIn(tween(180)),
        exit = if (reducedMotion) ExitTransition.None else fadeOut(tween(120))) {
        playerVisibility.AnimatedVisibility(visible = { !it },
            enter = if (reducedMotion) EnterTransition.None else fadeIn(tween(180)),
            exit = if (reducedMotion) ExitTransition.None else fadeOut(tween(120))) {
            CompositionLocalProvider(LocalPlayerSharedMotion provides PlayerSharedMotion(sharedMotion,this)) {
                val shown = if (now.id.isBlank()) lastTrack else now
                val active by remember(library, shown.id) {
                    library.trackIndex.map { it[shown.id] }.distinctUntilChanged()
                }.collectAsStateWithLifecycle(null)
                val track = active?.takeIf { it.id == shown.id }
                MiniPlayer(playback, shown, track?.favorite == true, onOpen, playback::toggle,
                    track?.let { { library.favorite(it) } }, onQueue)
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
