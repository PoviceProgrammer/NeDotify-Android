package ru.nedotify.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.*
import ru.nedotify.app.data.message
import ru.nedotify.app.data.CatalogAlbum
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.CatalogKind
import ru.nedotify.app.data.SearchSection
import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.tokens.DesignTokens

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
    val message by events.message.collectAsStateWithLifecycle()
    val snack=remember {SnackbarHostState()}
    LaunchedEffect(message) {message?.let {snack.showSnackbar(it);events.acknowledgeMessage(it)}}
    val reset by settings.preferenceReset.collectAsStateWithLifecycle()
    LaunchedEffect(reset) {reset?.let {snack.showSnackbar(it.message());settings.acknowledgePreferenceReset(it)}}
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
    val nowArtwork by remember(playback) {playback.playback.map {it.artwork}.distinctUntilChanged()}.collectAsStateWithLifecycle("")
    val firstArtwork by remember(library) {library.tracks.map {it.firstOrNull {track->track.coverUrl.isNotBlank()}?.coverUrl.orEmpty()}.distinctUntilChanged()}.collectAsStateWithLifecycle("")
    val playlistCovers by library.playlistCovers.collectAsStateWithLifecycle()
    val backgroundArtwork=if(destination.page==AppPage.COLLECTION)playlistCovers[destination.itemId].orEmpty().ifBlank {nowArtwork} else nowArtwork.ifBlank {firstArtwork}
    val atmosphere=rememberCoverAtmosphere(if(appearance.background || appearance.mode=="artwork")backgroundArtwork else "",appearance.offline)
    var widePlayerVisible by rememberSaveable {mutableStateOf(true)}
    NeDotifyTheme(appearance,dark,atmosphere?.accent) {
        CompositionLocalProvider(LocalBackdrop provides haze,LocalGlass provides appearance.glass,
            LocalOffline provides appearance.offline,LocalPowerSave provides powerSave) {
            SharedTransitionLayout(Modifier.fillMaxSize()) {
                val playerMotion = this
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val screenCapabilities = rememberDeviceScreenCapabilities(maxWidth.value.toInt(), maxHeight.value.toInt())
                    val preferredDock = DockPlacement.fromId(appearance.dockPlacement)
                    val activeDock = effectiveDockPlacement(preferredDock, screenCapabilities, appearance.dockOnInnerScreen)
                    val showDockSetting = shouldShowDockSetting(screenCapabilities, preferredDock, appearance.dockOnInnerScreen)
                    val showInnerScreenToggle = shouldShowInnerScreenDockSetting(screenCapabilities, appearance.dockOnInnerScreen)
                    val screenRole = currentDisplayScreenRole(screenCapabilities)
                    val wideScreenNow = isWideScreenForDock(screenCapabilities)
                    val libraryOverview=destination.page==AppPage.LIBRARY && destination.filter.isBlank()
                    val supportsPlayerPane=activeDock==DockPlacement.BOTTOM && !libraryOverview && maxWidth>=DesignTokens.Layout.paneBreakpoint.dp && maxHeight>=480.dp
                    val playerPane=supportsPlayerPane && widePlayerVisible
                    val playerOverlay=navigation.playerOpen && !playerPane
                    LaunchedEffect(playerPane,navigation.playerOpen) {
                        if(playerPane && navigation.playerOpen)navigate(navigation.showPlayer(false))
                    }
                    LiquidBackdrop(atmosphere,Modifier.fillMaxSize().hazeSource(haze),appearance.background,
                        prominentArtwork=destination.page==AppPage.HOME)
                    val onOpenPlayer:()->Unit={
                        if(supportsPlayerPane)widePlayerVisible=true else navigate(navigation.showPlayer())
                    }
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
                        AppPage.DOWNLOADS -> "Офлайн"
                        else -> "NeDotify"
                    }
                    LiquidAppChrome(navigation.selectedTab,title=title,
                        showProfile=destination.page !in setOf(AppPage.PROFILE,AppPage.SETTINGS),
                        onPlayer=if(!widePlayerVisible && supportsPlayerPane)onOpenPlayer else null,
                        onSettings=if(destination.page!=AppPage.SETTINGS){{navigate(navigation.open(AppDestination(AppPage.SETTINGS)))}}else null,
                        dockPlacement=activeDock,
                        swapDockBars=appearance.swapDockBars,
                        showHeader=destination.page!=AppPage.COLLECTION,
                        canGoBack=librarySection || destination.page in setOf(AppPage.PROFILE,AppPage.SETTINGS,AppPage.ARTIST,AppPage.ALBUM,AppPage.SEARCH_RESULTS),onBack=::goBack,
                        onProfile={navigate(navigation.open(AppDestination(AppPage.PROFILE)))},onTab={
                            if(it==navigation.selectedTab && navigation.canGoBack) goBack()
                            else navigate(navigation.openTabRoot(it))
                        },
                        modifier=if(playerOverlay)Modifier.semantics { hideFromAccessibility() } else Modifier,
                        miniPlayer={MiniPlayerHost(playback,library,onOpenPlayer,visible=!playerPane && !playerOverlay,scrubEnabled=appearance.miniPlayerScrub,sharedMotion=playerMotion)},
                        snackbar={if(!navigation.playerOpen)SnackbarHost(snack)}) {
                        Row(Modifier.fillMaxSize()) {
                            LiquidSwap(destination,Modifier.weight(1f).fillMaxHeight(),label="app-page",
                                direction={from,to-> if(to.page.ordinal>=from.page.ordinal)1 else -1}) { destination ->
                                val key="${destination.page}:${destination.itemId}:${destination.filter}"
                                SideEffect {visited.add(key)}
                                screenStates.SaveableStateProvider(key) {
                                    when(destination.page) {
                                        AppPage.HOME->HomeScreen(home,library,downloads,playback,onImport,{navigate(navigation.openTabRoot(RootTab.SEARCH))},openLibrary,openPlaylist)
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
                                            if(destination.page==AppPage.LIBRARY && destination.filter.isBlank()) LibraryOverview(openLibrary) {
                                                LibrarySetupProgress(transfers, connections)
                                            }
                                            else LibraryScreen(library,downloads,playback,onImport,{newPlaylist=true},openPlaylist,onFilter=openLibrary,onBack={navigate(navigation.back())},destination=destination,
                                                playlistHeader = {
                                                    LibrarySetupProgress(transfers, connections)
                                                    OutlinedButton(openLinkImport, Modifier.fillMaxWidth()) { Text("Импорт по ссылке") }
                                                })
                                        AppPage.PROFILE->ProfileScreen(profile,library,downloads,playback,openLibrary,{navigate(navigation.open(AppDestination(AppPage.SETTINGS)))})
                                        AppPage.SETTINGS->SettingsScreen(settings,connections,transfers,downloads,search,onImport,onScan,onExportBackup,onImportBackup,backupPickerOpen,onImportDesktop,onReopenWelcome,openLinkImport,showDockSetting=showDockSetting,wideScreenNow=wideScreenNow,showInnerScreenToggle=showInnerScreenToggle,screenRole=screenRole)
                                    }
                                }
                            }
                            AnimatedVisibility(playerPane,enter=expandHorizontally(tween(360,easing=LiquidEase),expandFrom=Alignment.End)+fadeIn(tween(240)),
                                exit=shrinkHorizontally(tween(290,easing=LiquidEase),shrinkTowards=Alignment.End)+fadeOut(tween(170))) {
                                Row {
                                    VerticalDivider()
                                    Box(Modifier.width(340.dp).fillMaxHeight()) {
                                        var paneLyricsOpen by rememberSaveable {mutableStateOf(false)}
                                        PlayerAtmosphere(rememberCoverAtmosphere(if(appearance.background || paneLyricsOpen)nowArtwork else "",appearance.offline),appearance.background || paneLyricsOpen,lyricsScrim=paneLyricsOpen && dark) {
                                            PlayerScreen(playback,library,lyrics,settings,onClose={widePlayerVisible=false},handleBack=false,onLyricsVisibleChange={paneLyricsOpen=it})
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val playerOrigin=TransformOrigin(.5f,.95f)
                    AnimatedVisibility(playerOverlay,Modifier.fillMaxSize(),
                        enter=slideInVertically(tween(455,easing=LiquidEase)){it/2} +
                            scaleIn(tween(455,easing=LiquidEase),initialScale=.87f,transformOrigin=playerOrigin) + fadeIn(tween(245)),
                        exit=slideOutVertically(tween(335,easing=LiquidEase)){it/2} +
                            scaleOut(tween(335,easing=LiquidEase),targetScale=.87f,transformOrigin=playerOrigin) + fadeOut(tween(185,65))) {
                        val playerAtmosphere=rememberCoverAtmosphere(nowArtwork,appearance.offline)
                        val expandedMotion=PlayerSharedMotion(playerMotion,this)
                        var overlayLyricsOpen by rememberSaveable {mutableStateOf(false)}
                        NeDotifyTheme(appearance,dark,playerAtmosphere?.accent) {
                            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                                awaitPointerEventScope { while (true) awaitPointerEvent() }
                            }) {
                                PlayerAtmosphere(playerAtmosphere,appearance.background || overlayLyricsOpen,lyricsScrim=overlayLyricsOpen && dark) {
                                    Scaffold(containerColor=Color.Transparent,contentWindowInsets=WindowInsets.safeDrawing,snackbarHost={SnackbarHost(snack)}) {padding->
                                        Box(Modifier.fillMaxSize().padding(padding)) {
                                            CompositionLocalProvider(LocalPlayerSharedMotion provides expandedMotion) {
                                                PlayerScreen(playback,library,lyrics,settings,onClose={navigate(navigation.showPlayer(false))},handleBack=playerOverlay,onLyricsVisibleChange={overlayLyricsOpen=it})
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if(newPlaylist)LiquidAlertDialog(onDismissRequest={newPlaylist=false},title={Text("Новый плейлист")},
                        text={OutlinedTextField(name,{name=it.take(120)},label={Text("Название")},singleLine=true)},
                        confirmButton={TextButton({library.createPlaylist(name);name="";newPlaylist=false},enabled=name.isNotBlank()){Text("Создать")}},
                        dismissButton={TextButton({newPlaylist=false}){Text("Отмена")}})
                    BackupPreviewHost(transfers)
                    CatalogBrowserHost(connections)
                    if (linkImportOpen) PlaylistLinkDialog(connections) { linkImportOpen = false }
                }
            }
        }
    }
}

@Composable
private fun PlayerAtmosphere(atmosphere:CoverAtmosphere?,enabled:Boolean,lyricsScrim:Boolean=false,content:@Composable ()->Unit) {
    val backdrop=remember {HazeState()}
    Box(Modifier.fillMaxSize()) {
        LiquidBackdrop(atmosphere,Modifier.fillMaxSize().hazeSource(backdrop),enabled,prominentArtwork=true,lyricsScrim=lyricsScrim)
        CompositionLocalProvider(LocalBackdrop provides backdrop,content=content)
    }
}

@Composable
internal fun RootNavigation(selected:RootTab,rail:Boolean,onSelect:(RootTab)->Unit) {
    val items=listOf(Triple(RootTab.HOME,"Главная",LiquidIcons.Home),Triple(RootTab.SEARCH,"Поиск",LiquidIcons.Search),Triple(RootTab.LIBRARY,"Библиотека",LiquidIcons.Library))
    if(rail)items.forEach {(tab,label,icon)->NavigationRailItem(selected==tab,{onSelect(tab)},icon={Icon(icon,null)},label={Text(label)})}
    else LiquidBottomNavigation(selected,onSelect)
}

@Composable
private fun MiniPlayerHost(playback:PlaybackConnection,library:LibraryViewModel,onOpen:()->Unit,visible:Boolean,scrubEnabled:Boolean,sharedMotion:SharedTransitionScope) {
    val now by playback.playback.collectAsStateWithLifecycle()
    val tracks by library.tracks.collectAsStateWithLifecycle()
    val active=remember(tracks,now.id) {tracks.firstOrNull {it.id==now.id}}
    var lastTrack by remember {mutableStateOf(now)}
    SideEffect {if(now.id.isNotBlank())lastTrack=now}
    AnimatedVisibility(visible && now.id.isNotBlank(), enter=expandVertically(tween(350,easing=LiquidEase))+fadeIn(tween(225)),
        exit=shrinkVertically(tween(260,easing=LiquidEase))+fadeOut(tween(155))) {
        CompositionLocalProvider(LocalPlayerSharedMotion provides PlayerSharedMotion(sharedMotion,this)) {
            MiniPlayer(playback,if(now.id.isBlank())lastTrack else now,active?.favorite==true,onOpen,playback::toggle,{active?.let(library::favorite)},scrubEnabled=scrubEnabled)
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
