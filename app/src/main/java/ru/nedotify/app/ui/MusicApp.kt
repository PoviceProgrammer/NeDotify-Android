package ru.nedotify.app.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.*
import ru.nedotify.app.data.message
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
    backupPickerOpen:Boolean=false,onImportDesktop:(String)->Unit={}) {
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    val dark=appearanceIsDark(appearance,isSystemInDarkTheme())
    val powerSave=rememberPowerSaveMode()
    var encodedNavigation by rememberSaveable {mutableStateOf(encodeNavigation(AppNavigationState()))}
    val navigation=remember(encodedNavigation) {decodeNavigation(encodedNavigation)}
    fun navigate(next:AppNavigationState) {encodedNavigation=encodeNavigation(next)}
    val destination=navigation.current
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
            AppPage.LIBRARY->library.setLibraryFilter(destination.filter.ifEmpty {"playlists"})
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
    BackHandler(navigation.canGoBack) {navigate(navigation.back())}
    var newPlaylist by rememberSaveable {mutableStateOf(false)}
    var name by rememberSaveable {mutableStateOf("")}
    val haze=remember {HazeState()}
    val openLibrary:(String)->Unit={filter->
        library.setLibraryFilter(filter)
        navigate(navigation.open(AppDestination(AppPage.LIBRARY,filter=filter)))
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
    NeDotifyTheme(dark,appearanceAccent(appearance),if(appearance.mode=="artwork")atmosphere?.accent?:Color(0xFFDFBCCD) else null) {
        CompositionLocalProvider(LocalBackdrop provides haze,LocalGlass provides appearance.glass,
            LocalOffline provides appearance.offline,LocalPowerSave provides powerSave) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val playerPane=maxWidth>=DesignTokens.Layout.paneBreakpoint.dp && maxHeight>=480.dp && widePlayerVisible
                LaunchedEffect(playerPane,navigation.playerOpen) {
                    if(playerPane && navigation.playerOpen)navigate(navigation.showPlayer(false))
                }
                LiquidBackdrop(atmosphere,Modifier.fillMaxSize().hazeSource(haze),appearance.background)
                val onOpenPlayer:()->Unit={
                    if(maxWidth>=840.dp && maxHeight>=480.dp)widePlayerVisible=true else navigate(navigation.showPlayer())
                }
                LiquidAppChrome(navigation.selectedTab,title=when(destination.page){AppPage.SEARCH->"Поиск";AppPage.PROFILE->"Профиль";AppPage.SETTINGS->"Настройки";AppPage.LIBRARY,AppPage.DOWNLOADS->"Библиотека";else->"NeDotify"},
                    showProfile=destination.page !in setOf(AppPage.PROFILE,AppPage.SETTINGS),
                    onPlayer=if(!widePlayerVisible && maxWidth>=840.dp && maxHeight>=480.dp)onOpenPlayer else null,
                    onSettings=if(destination.page!=AppPage.SETTINGS){{navigate(navigation.open(AppDestination(AppPage.SETTINGS)))}}else null,
                    showHeader=destination.page!=AppPage.COLLECTION,
                    canGoBack=destination.page in setOf(AppPage.PROFILE,AppPage.SETTINGS),onBack={navigate(navigation.back())},
                    onProfile={navigate(navigation.open(AppDestination(AppPage.PROFILE)))},onTab={navigate(navigation.selectTab(it))},
                    miniPlayer={if(!playerPane)MiniPlayerHost(playback,library,onOpenPlayer)},
                    snackbar={if(!navigation.playerOpen)SnackbarHost(snack)}) {
                    Row(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            val key="${destination.page}:${destination.itemId}:${destination.filter}"
                            SideEffect {visited.add(key)}
                            screenStates.SaveableStateProvider(key) {
                                when(destination.page) {
                                    AppPage.HOME->HomeScreen(home,library,downloads,playback,onImport,{navigate(navigation.selectTab(RootTab.SEARCH))},openLibrary,openPlaylist)
                                    AppPage.SEARCH->SearchScreen(search,library,downloads,playback)
                                    AppPage.LIBRARY,AppPage.COLLECTION,AppPage.DOWNLOADS->LibraryScreen(library,downloads,playback,onImport,{newPlaylist=true},openPlaylist,onFilter=openLibrary,onBack={navigate(navigation.back())})
                                    AppPage.PROFILE->ProfileScreen(profile,library,downloads,playback,openLibrary,{navigate(navigation.open(AppDestination(AppPage.SETTINGS)))})
                                    AppPage.SETTINGS->SettingsScreen(settings,connections,transfers,downloads,search,onImport,onScan,onExportBackup,onImportBackup,backupPickerOpen,onImportDesktop)
                                }
                            }
                        }
                        if(playerPane){
                            VerticalDivider()
                            Box(Modifier.width(340.dp).fillMaxHeight()){PlayerScreen(playback,library,lyrics,settings,onClose={widePlayerVisible=false},handleBack=false)}
                        }
                    }
                }
                if(navigation.playerOpen && !playerPane)Dialog(onDismissRequest={navigate(navigation.showPlayer(false))},
                    properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
                    val view=androidx.compose.ui.platform.LocalView.current
                    DisposableEffect(view,dark) {
                        val window=(view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
                        window?.let {androidx.core.view.WindowCompat.getInsetsController(it,view).apply {isAppearanceLightStatusBars=!dark;isAppearanceLightNavigationBars=!dark}}
                        onDispose {}
                    }
                    val playerAtmosphere=rememberCoverAtmosphere(nowArtwork,appearance.offline)
                    NeDotifyTheme(dark,appearanceAccent(appearance),if(appearance.mode=="artwork")playerAtmosphere?.accent else null) {
                        Box(Modifier.fillMaxSize()) {
                            LiquidBackdrop(playerAtmosphere,Modifier.fillMaxSize(),appearance.background)
                            Scaffold(containerColor=Color.Transparent,contentWindowInsets=WindowInsets.safeDrawing,snackbarHost={SnackbarHost(snack)}) {padding->
                                Box(Modifier.fillMaxSize().padding(padding)) {
                                    PlayerScreen(playback,library,lyrics,settings,onClose={navigate(navigation.showPlayer(false))})
                                }
                            }
                        }
                    }
                }
                if(newPlaylist)AlertDialog(onDismissRequest={newPlaylist=false},title={Text("Новый плейлист")},
                    text={OutlinedTextField(name,{name=it.take(120)},label={Text("Название")},singleLine=true)},
                    confirmButton={TextButton({library.createPlaylist(name);name="";newPlaylist=false},enabled=name.isNotBlank()){Text("Создать")}},
                    dismissButton={TextButton({newPlaylist=false}){Text("Отмена")}})
                BackupPreviewHost(transfers)
                CatalogBrowserHost(connections)
            }
        }
    }
}

@Composable
internal fun RootNavigation(selected:RootTab,rail:Boolean,onSelect:(RootTab)->Unit) {
    val items=listOf(Triple(RootTab.HOME,"Главная",LiquidIcons.Home),Triple(RootTab.SEARCH,"Поиск",LiquidIcons.Search),Triple(RootTab.LIBRARY,"Библиотека",LiquidIcons.Library))
    if(rail)items.forEach {(tab,label,icon)->NavigationRailItem(selected==tab,{onSelect(tab)},icon={Icon(icon,null)},label={Text(label)})}
    else LiquidBottomNavigation(selected,onSelect)
}

@Composable
private fun MiniPlayerHost(playback:PlaybackConnection,library:LibraryViewModel,onOpen:()->Unit) {
    val now by playback.playback.collectAsStateWithLifecycle()
    val tracks by library.tracks.collectAsStateWithLifecycle()
    val active=remember(tracks,now.id) {tracks.firstOrNull {it.id==now.id}}
    if(now.id.isNotBlank())MiniPlayer(playback,now,active?.favorite==true,onOpen,playback::toggle,{active?.let(library::favorite)})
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
