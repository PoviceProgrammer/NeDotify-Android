package ru.nedotify.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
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
    backupPickerOpen:Boolean=false,onImportDesktop:(String)->Unit={},onReopenWelcome:(()->Unit)?=null) {
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    val dark=appearanceIsDark(appearance,isSystemInDarkTheme())
    val powerSave=rememberPowerSaveMode()
    var linkImportOpen by rememberSaveable { mutableStateOf(false) }
    val openLinkImport = { linkImportOpen = true }
    var encodedNavigation by rememberSaveable {mutableStateOf(encodeNavigation(AppNavigationState()))}
    val navigation=remember(encodedNavigation) {decodeNavigation(encodedNavigation)}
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
        val page=when(route) {"settings"->AppPage.SETTINGS;"profile"->AppPage.PROFILE;"search"->AppPage.SEARCH;"library"->AppPage.LIBRARY;else->null}
        page?.let {navigate(navigation.open(AppDestination(it)))}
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
    LaunchedEffect(events, snack) {
        events.message.filterNotNull().collect { message ->
            launch { snack.showSnackbar(message) }
            events.acknowledgeMessage(message)
        }
    }
    val reset by settings.preferenceReset.collectAsStateWithLifecycle()
    LaunchedEffect(reset) {reset?.let {snack.showSnackbar(it.message());settings.acknowledgePreferenceReset(it)}}
    val userProfile by profile.profile.collectAsStateWithLifecycle()
    var openedMixId by rememberSaveable { mutableStateOf<String?>(null) }
    val dailyMixes by home.discovery.recommendation.collectAsStateWithLifecycle()
    val mixOpen=destination.page==AppPage.HOME && dailyMixes.dailyMixes.any {it.id==openedMixId}
    val smartOpen=destination.filter=="smart" && library.discovery.selectedSmartId.collectAsStateWithLifecycle().value!=null
    fun goBack() {
        val legacyLibrary=destination.page==AppPage.LIBRARY && destination.filter.isNotBlank()
        when {
            navigation.playerOpen -> navigate(navigation.back())
            smartOpen -> library.discovery.closeSmart()
            legacyLibrary -> navigate(navigation.openTabRoot(RootTab.LIBRARY))
            else -> navigate(navigation.back())
        }
    }
    BackHandler(navigation.canGoBack) {goBack()}
    var newPlaylist by rememberSaveable {mutableStateOf(false)}
    var name by rememberSaveable {mutableStateOf("")}
    val haze=remember {HazeState()}
    val openLibrary:(String)->Unit={filter->
        if(filter=="smart" && destination.filter!="smart")library.discovery.closeSmart()
        navigate(navigation.openLibrarySection(filter))
    }
    val openPlaylist:(String)->Unit={id->
        library.openPlaylist(id)
        navigate(navigation.open(AppDestination(AppPage.COLLECTION,id)))
    }
    val currentArtwork by remember(playback) {
        playback.playback.map { it.artwork }.distinctUntilChanged()
    }.collectAsStateWithLifecycle("")
    var playerTab by rememberSaveable {mutableIntStateOf(0)}
    val themeAtmosphere = if (appearance.mode == "artwork" && !powerSave) {
        val firstLibraryArtwork by remember(library) {
            library.tracks.map { tracks -> tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() }
                .distinctUntilChanged()
        }.collectAsStateWithLifecycle("")
        val playlistArtwork = if (destination.page == AppPage.COLLECTION) {
            library.playlistCovers.collectAsStateWithLifecycle().value[destination.itemId].orEmpty()
        } else ""
        rememberCoverAtmosphere(playlistArtwork.ifBlank { currentArtwork.ifBlank { firstLibraryArtwork } }, appearance.offline)
    } else null
    NeDotifyTheme(appearance, dark, artworkColor = themeAtmosphere?.accent) {
        TopNotificationTimeout(snack)
        val transferNotice = playlistTransferNotice(connections)
        CompositionLocalProvider(LocalBackdrop provides haze,LocalGlass provides appearance.glass,
            LocalOffline provides appearance.offline,LocalPowerSave provides powerSave,
            LocalTopNotifications provides notices,
            LocalTransferNotice provides transferNotice.takeUnless { linkImportOpen }) {
            SharedTransitionLayout(Modifier.fillMaxSize()) {
                val playerMotion = this
                Box(Modifier.fillMaxSize()) {
                    val playerOverlay = navigation.playerOpen
                    val reducedMotion = LocalReduceMotion.current
                    val playerArtwork = currentArtwork.takeIf {
                        !powerSave && (appearance.background || appearance.mode == "artwork")
                    }.orEmpty()

                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).hazeSource(haze))
                    val onOpenPlayer:()->Unit={navigate(navigation.showPlayer())}
                    val librarySection=destination.page==AppPage.LIBRARY_SECTION || destination.page==AppPage.DOWNLOADS ||
                        destination.page==AppPage.LIBRARY && destination.filter.isNotBlank()
                    val title=when(destination.page) {
                        AppPage.SEARCH -> "Поиск"
                        AppPage.SEARCH_RESULTS -> SearchSection.valueOf(destination.filter).label
                        AppPage.ARTIST -> "Артист"
                        AppPage.ALBUM -> "Альбом"
                        AppPage.PROFILE -> "Профиль"
                        AppPage.SETTINGS -> "Настройки"
                        AppPage.LIBRARY, AppPage.LIBRARY_SECTION -> librarySectionTitle(destination.filter)
                        AppPage.DOWNLOADS -> librarySectionTitle("downloads")
                        else -> "NeDotify"
                    }
                    LiquidAppChrome(navigation.selectedTab,title=title,
                        showProfile=destination.page !in setOf(AppPage.PROFILE,AppPage.SETTINGS),
                        settingsSelected=destination.page==AppPage.SETTINGS,
                        onSettings={navigate(navigation.open(AppDestination(AppPage.SETTINGS)))},
                        showHeader=destination.page!=AppPage.COLLECTION && !smartOpen && !mixOpen,
                        profileName=userProfile.name,
                        performanceMode=appearance.reduceMotion,
                        canGoBack=librarySection || destination.page in setOf(AppPage.PROFILE,AppPage.SETTINGS,AppPage.ARTIST,AppPage.ALBUM,AppPage.SEARCH_RESULTS),onBack=::goBack,
                        onProfile={navigate(navigation.open(AppDestination(AppPage.PROFILE)))},onTab={navigate(navigation.selectChromeTab(it))},
                        modifier=if(playerOverlay)Modifier.semantics { hideFromAccessibility() } else Modifier,
                        miniPlayer={
                            // The mini player keeps the Classic palette, typography and press feedback in both UI styles.
                            NeDotifyTheme(appearance.copy(uiStyle = "classic"), dark, artworkColor = themeAtmosphere?.accent) {
                            MiniPlayerHost(playback,library,onOpenPlayer,
                                onQueue={playerTab=1;onOpenPlayer()},visible=!playerOverlay,sharedMotion=playerMotion)
                        }}) {
                        // The authored press feedback follows the UI style; the chrome slots stay Material.
                        BrandedPageInteraction {
                        LiquidSwap(destination,Modifier.fillMaxSize(),label="app-page",
                            direction={from,to-> if(to.page.ordinal>=from.page.ordinal)1 else -1}) { destination ->
                            val key="${destination.page}:${destination.itemId}:${destination.filter}"
                            SideEffect {visited.add(key)}
                            screenStates.SaveableStateProvider(key) {
                                when(destination.page) {
                                    AppPage.HOME -> HomeScreen(home, library, downloads, playback, onImport,
                                        { navigate(navigation.openTabRoot(RootTab.SEARCH)) }, openLibrary, openPlaylist,
                                        onOpenPlayer, artworkBackground = appearance.background,
                                        handleBack = !playerOverlay && navigation.current == destination,
                                        openedMixId = openedMixId, onMixChange = { openedMixId = it })
                                    AppPage.SEARCH, AppPage.SEARCH_RESULTS -> SearchScreen(search, library, downloads, playback,
                                        section = if (destination.page == AppPage.SEARCH_RESULTS) SearchSection.valueOf(destination.filter) else null,
                                        onShowMore = { navigate(navigation.open(AppDestination(AppPage.SEARCH_RESULTS, filter = it.name))) },
                                        onOpenPlayer = onOpenPlayer,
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
                                                playlists.take(5).map {
                                                    LiquidPlaylistCard(it.playlist.id, it.playlist.name, it.count,
                                                        covers[it.playlist.id].orEmpty())
                                                }
                                            }
                                            LibraryOverview(openLibrary, cards, openPlaylist, { newPlaylist = true }) {
                                                BrandedOutlinedButton(openLinkImport, Modifier.fillMaxWidth()) { Text("Импорт плейлистов") }
                                                LibrarySetupProgress(transfers, connections)
                                            }
                                        } else LibraryScreen(library,downloads,playback,onImport,{newPlaylist=true},openPlaylist,onFilter=openLibrary,onBack={navigate(navigation.back())},destination=destination,
                                            playlistHeader = {
                                                LibrarySetupProgress(transfers, connections)
                                                BrandedOutlinedButton(openLinkImport, Modifier.fillMaxWidth()) { Text("Импорт плейлистов") }
                                            })
                                    AppPage.PROFILE->ProfileScreen(profile,library,downloads,playback,openLibrary,{navigate(navigation.open(AppDestination(AppPage.SETTINGS)))})
                                    AppPage.SETTINGS->SettingsScreen(settings,connections,transfers,downloads,search,onImport,onScan,onExportBackup,onImportBackup,backupPickerOpen,onImportDesktop,onReopenWelcome,openLinkImport)
                                }
                            }
                        }
                        }
                    }
                    val playerOrigin=TransformOrigin(.5f,.95f)
                    AnimatedVisibility(playerOverlay,Modifier.fillMaxSize(),
                        enter = if (reducedMotion) EnterTransition.None else slideInVertically(tween(300, easing = LiquidEase)) { it / 8 } +
                            scaleIn(tween(300, easing = LiquidEase), initialScale = .97f, transformOrigin = playerOrigin) + fadeIn(tween(220)),
                        exit = if (reducedMotion) ExitTransition.None else slideOutVertically(tween(220, easing = LiquidEase)) { it / 8 } +
                            fadeOut(tween(150))) {
                        val playerAtmosphere = rememberCoverAtmosphere(playerArtwork, appearance.offline)
                        val expandedMotion=PlayerSharedMotion(playerMotion,this)
                        // Player overlay pins Classic visuals in both UI styles.
                        NeDotifyTheme(appearance.copy(uiStyle = "classic"),dark,playerAtmosphere?.accent) {
                            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                                awaitPointerEventScope { while (true) awaitPointerEvent() }
                            }) {
                                PlayerAtmosphere(playerAtmosphere,appearance.background) {
                                    Scaffold(containerColor = Color.Transparent,
                                        contentColor = MaterialTheme.colorScheme.onBackground,
                                        contentWindowInsets = WindowInsets.safeDrawing) { padding ->
                                        Box(Modifier.fillMaxSize().padding(padding)) {
                                            CompositionLocalProvider(LocalPlayerSharedMotion provides expandedMotion) {
                                                PlayerScreen(playback,library,lyrics,settings,playerTab,{playerTab=it},onClose={navigate(navigation.showPlayer(false))},handleBack=playerOverlay)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if(newPlaylist)LiquidAlertDialog(onDismissRequest={name="";newPlaylist=false},title={Text("Новый плейлист")},
                        text={BrandedField(name,{name=it.take(120)},label={Text("Название")},singleLine=true)},
                        confirmButton={WindowAction({library.createPlaylist(name);name="";newPlaylist=false},enabled=name.isNotBlank()){Text("Создать")}},
                        dismissButton={WindowAction({name="";newPlaylist=false}){Text("Отмена")}})
                    BackupPreviewHost(transfers)
                    CatalogBrowserHost(connections)
                    if (linkImportOpen) PlaylistLinkDialog(connections) { linkImportOpen = false }
                    if (notices.dialogs.isEmpty()) TopNotificationHost(Modifier.align(Alignment.TopCenter))
                }
            }
        }
    }
}

@Composable
private fun PlayerAtmosphere(atmosphere:CoverAtmosphere?,enabled:Boolean,content:@Composable ()->Unit) {
    val backdrop=remember {HazeState()}
    Box(Modifier.fillMaxSize()) {
        LiquidBackdrop(
            atmosphere,
            Modifier.fillMaxSize().hazeSource(backdrop),
            enabled = enabled,
            prominentArtwork = true,
        )
        CompositionLocalProvider(LocalBackdrop provides backdrop,content=content)
    }
}

@Composable
private fun MiniPlayerHost(playback:PlaybackConnection,library:LibraryViewModel,onOpen:()->Unit,onQueue:()->Unit,
    visible:Boolean,sharedMotion:SharedTransitionScope) {
    val now by playback.playback.collectAsStateWithLifecycle()
    var lastTrack by remember {mutableStateOf(now)}
    SideEffect {if(now.id.isNotBlank())lastTrack=now}
    val reducedMotion = LocalReduceMotion.current
    AnimatedVisibility(visible && now.id.isNotBlank(),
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
