package ru.nedotify.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material3.Text
import android.provider.Settings
import ru.nedotify.app.data.AuthPkce
import ru.nedotify.app.data.WelcomeGateState
import ru.nedotify.app.ui.*
import ru.nedotify.app.ui.style.controls.*
import ru.nedotify.app.ui.state.*

/**
 * The OAuth callback that was already delivered.
 *
 * The marker lives in a ViewModel on purpose: it survives a configuration
 * change. Consumed intent data is cleared and task-history launches are ignored,
 * so an old one-time OAuth code cannot replay after process death.
 */
class OAuthDeliveryViewModel:ViewModel() {
    private var delivered:String?=null
    /** Whether the callback must be delivered now. */
    fun take(uri:String):Boolean=if(delivered==uri)false else {delivered=uri;true}
}

class MainActivity:ComponentActivity() {
    private companion object {
        @Volatile
        var coldSplashPlayed = false
    }
    private fun whenReady(action:()->Unit) {lifecycleScope.launch {
        (application as NeDotifyApp).awaitUiBootstrap()
        action()
    }}
    private val home:HomeViewModel by viewModels()
    private val library:LibraryViewModel by viewModels()
    private val search:SearchViewModel by viewModels()
    private val downloads:DownloadsViewModel by viewModels()
    private val settings:SettingsViewModel by viewModels()
    private val profile:ProfileViewModel by viewModels()
    private val lyrics:LyricsViewModel by viewModels()
    private val connections:ConnectionsViewModel by viewModels()
    private val transfers:TransfersViewModel by viewModels()
    private val welcome:WelcomeViewModel by viewModels()
    private val events get()=(application as NeDotifyApp).uiEvents
    private val playback get()=(application as NeDotifyApp).playbackConnection
    private val delivery:OAuthDeliveryViewModel by viewModels()
    override fun onNewIntent(intent:Intent) {super.onNewIntent(intent);setIntent(intent);readOAuth(intent)}
    /**
     * The OAuth callback of an intent.
     *
     * Fresh browser callbacks are read on creation and onNewIntent. Task
     * history is not a fresh browser delivery of a one-time authorization code.
     */
    private fun readOAuth(intent:Intent) {
        if(intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0)return
        val uri=intent.data?:return
        if(!AuthPkce.isRedirect(uri.toString(), AuthPkce.redirectUri(this)))return
        whenReady {
            if(delivery.take(uri.toString()))connections.handleSpotifyRedirect(uri.toString())
            intent.data=null
        }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        readOAuth(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                events.openYouTubeOriginal.collect { url ->
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                    } catch (_: android.content.ActivityNotFoundException) {
                        events.postMessage("Не удалось открыть YouTube")
                    } catch (_: SecurityException) {
                        events.postMessage("Не удалось открыть YouTube")
                    }
                }
            }
        }
        val shouldShowColdSplash = !coldSplashPlayed && savedInstanceState == null
        if (shouldShowColdSplash) coldSplashPlayed = true
        setContent {
            val gate by welcome.gate.collectAsStateWithLifecycle()
            val draft by welcome.draft.collectAsStateWithLifecycle()
            val startupError by welcome.startupError.collectAsStateWithLifecycle()
            val ready = gate == WelcomeGateState.SHOW_APP
            var revealPhase by rememberSaveable {
                mutableStateOf(if (shouldShowColdSplash) StartupRevealPhase.SPLASH else StartupRevealPhase.CONTENT)
            }
            var splashPartsSettled by rememberSaveable { mutableStateOf(!shouldShowColdSplash) }
            var showStartupSkeleton by rememberSaveable { mutableStateOf(false) }
            val splashLogoExitAlpha = remember { Animatable(if (shouldShowColdSplash) 1f else 0f) }
            val splashBackdropExitAlpha = remember { Animatable(if (shouldShowColdSplash) 1f else 0f) }
            val startupContentAlpha = remember { Animatable(if (shouldShowColdSplash) 0f else 1f) }
            val homeLibraryLoaded by remember(home) {
                home.homeLibrary.map { it != null }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(false)
            LaunchedEffect(ready) {
                if (ready) home.discovery.loadRecommendations()
            }
            val latestHomeLoaded by rememberUpdatedState(homeLibraryLoaded)
            LaunchedEffect(revealPhase, ready) {
                when (revealPhase) {
                    StartupRevealPhase.SPLASH_EXIT -> {
                        // Give the already-mounted Home screen a moment to finish its first local draw
                        // underneath the opaque black curtain so the dissolve reveals real populated UI.
                        var waited = 0L
                        while (!latestHomeLoaded && waited < 450L) {
                            delay(25L)
                            waited += 25L
                        }
                        if (ready && latestHomeLoaded) {
                            showStartupSkeleton = false
                            startupContentAlpha.snapTo(1f)
                        } else if (ready) {
                            showStartupSkeleton = true
                            startupContentAlpha.snapTo(0f)
                        }
                        // Ensure at least 2 composited frames under the black curtain before dissolving.
                        withFrameNanos {}
                        withFrameNanos {}
                        // Stage 1: S gently lifts & fades out completely over pure black (zero ghosting over Home UI).
                        // Home continues composing/decoding covers in the background during these 200 ms.
                        splashLogoExitAlpha.animateTo(
                            0f,
                            tween(durationMillis = SPLASH_LOGO_EXIT_MS, easing = SplashExitEase),
                        )
                        // Let HWUI commit any newly decoded Home covers before opening the curtain.
                        withFrameNanos {}
                        // Stage 2: Pure black curtain dissolves smoothly via drawBehind (no full-screen saveLayer,
                        // no scaling of the Haze-blurred MusicApp root) directly onto the populated Home screen.
                        splashBackdropExitAlpha.animateTo(
                            0f,
                            tween(durationMillis = SPLASH_EXIT_FADE_MS, easing = SplashExitEase),
                        )
                        revealPhase = if (ready && showStartupSkeleton) {
                            StartupRevealPhase.SKELETON
                        } else {
                            showStartupSkeleton = false
                            startupContentAlpha.snapTo(1f)
                            StartupRevealPhase.CONTENT
                        }
                    }
                    StartupRevealPhase.SKELETON -> {
                        if (!ready || latestHomeLoaded) {
                            if (!ready) {
                                showStartupSkeleton = false
                                startupContentAlpha.snapTo(1f)
                                revealPhase = StartupRevealPhase.CONTENT
                            } else {
                                withFrameNanos {}
                                revealPhase = StartupRevealPhase.REVEALING
                            }
                        } else {
                            var waited = 0L
                            while (!latestHomeLoaded && waited < 1_500L) {
                                delay(25L)
                                waited += 25L
                            }
                            withFrameNanos {}
                            revealPhase = StartupRevealPhase.REVEALING
                        }
                    }
                    StartupRevealPhase.REVEALING -> {
                        withFrameNanos {}
                        startupContentAlpha.animateTo(
                            1f,
                            tween(durationMillis = SPLASH_CONTENT_REVEAL_MS, easing = SplashEaseOut),
                        )
                        showStartupSkeleton = false
                        revealPhase = StartupRevealPhase.CONTENT
                    }
                    else -> Unit
                }
            }
            var musicPermissionAsked by rememberSaveable {mutableStateOf(false)}
            LaunchedEffect(Unit) {
                welcome.load()
                val persistedAsked=withContext(Dispatchers.IO) {getPreferences(MODE_PRIVATE).getBoolean("music_permission_asked",false)}
                musicPermissionAsked=musicPermissionAsked || persistedAsked
            }
            LaunchedEffect(events) {events.openExternalUrl.collect {url->
                val uri=url.toUri()
                if(uri.scheme=="https" && uri.host=="accounts.spotify.com")try {startActivity(Intent(Intent.ACTION_VIEW,uri))}
                catch(_:Exception) {events.message.value="Не удалось открыть браузер для входа"}
            }}
            val appearance by if(ready)settings.appearance.collectAsStateWithLifecycle() else remember {mutableStateOf(ru.nedotify.app.data.Appearance())}
            val dark=appearanceIsDark(draft?.appearance ?: appearance,isSystemInDarkTheme())
            val splashBarsDark = revealPhase == StartupRevealPhase.SPLASH || revealPhase == StartupRevealPhase.SPLASH_EXIT
            LaunchedEffect(dark, splashBarsDark) {
                val bars=if(dark || splashBarsDark)SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    else SystemBarStyle.light(android.graphics.Color.TRANSPARENT,android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle=bars,navigationBarStyle=bars)
            }
            var documentsOpen by rememberSaveable {mutableStateOf(false)}
            val documents=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                documentsOpen=false
                val accepted=uris.filter { uri ->
                    try {contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);true}
                    catch(_:SecurityException){false}
                }
                if(accepted.size!=uris.size)events.message.value="Часть файлов нельзя сохранить. Выберите их через другое хранилище"
                whenReady {transfers.importUris(accepted)}
            }
            var backupPickerOpen by rememberSaveable {mutableStateOf(false)}
            val exportBackup=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {uri->
                backupPickerOpen=false
                uri?.let {whenReady {transfers.exportBackup(it)}}
            }
            val importBackup=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
                backupPickerOpen=false
                uri?.let {whenReady {transfers.inspectBackup(it)}}
            }
            var desktopOrigin by rememberSaveable {mutableStateOf("")}
            val desktopImport=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
                backupPickerOpen=false
                if(uri!=null)whenReady {transfers.inspectDesktopBackup(listOf(uri),desktopOrigin)}
            }
            var avatarPickerOpen by rememberSaveable {mutableStateOf(false)}
            val avatar=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
                avatarPickerOpen=false
                if(uri!=null)try {
                    contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    whenReady {profile.attachAvatar(uri)}
                } catch(_:SecurityException) {events.message.value="Хранилище не разрешило сохранить доступ к изображению"}
            }
            LaunchedEffect(events) {events.requestAvatar.collect {
                if(!avatarPickerOpen) {
                    avatarPickerOpen=true
                    try {avatar.launch(arrayOf("image/*"))}
                    catch(_:Exception) {avatarPickerOpen=false;events.message.value="Не удалось открыть выбор изображения"}
                }
            }}
            var pendingLocalTrackId by rememberSaveable {mutableStateOf<String?>(null)}
            val localFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
                val trackId=pendingLocalTrackId
                pendingLocalTrackId=null
                if(uri!=null && trackId!=null) {
                    try {
                        contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        whenReady {transfers.attachLocalFile(trackId,uri)}
                    } catch(_:SecurityException) {
                        events.message.value="Хранилище не разрешило сохранить доступ к файлу. Выберите его через другое хранилище"
                    }
                }
            }
            LaunchedEffect(events) {events.requestLocalFile.collect {trackId->
                if(pendingLocalTrackId==null) {
                    pendingLocalTrackId=trackId
                    try {localFile.launch(arrayOf("audio/*"))}
                    catch(_:Exception) {
                        pendingLocalTrackId=null
                        events.message.value="Не удалось открыть выбор аудиофайла"
                    }
                }
            }}
            var pendingPlaylistFileTarget by rememberSaveable { mutableStateOf<String?>(null) }
            val playlistFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                val target = pendingPlaylistFileTarget
                pendingPlaylistFileTarget = null
                if (uri != null) whenReady {
                    if (target == "welcome") welcome.importPlaylistFile(uri)
                    else connections.importPlaylistFile(uri)
                }
            }
            LaunchedEffect(events) { events.requestPlaylistFile.collect { target ->
                if (pendingPlaylistFileTarget == null) {
                    pendingPlaylistFileTarget = target
                    try {
                        playlistFile.launch(arrayOf("audio/x-mpegurl", "audio/mpegurl", "application/vnd.apple.mpegurl", "text/plain", "application/octet-stream", "*/*"))
                    } catch (_: Exception) {
                        pendingPlaylistFileTarget = null
                        events.message.value = "Не удалось открыть выбор файла плейлиста"
                    }
                }
            } }
            val musicPermission=if(Build.VERSION.SDK_INT>=33)Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
            val welcomePermissions = rememberWelcomePermissions(this@MainActivity, musicPermission, musicPermissionAsked, events::postMessage)
            var scanAccessDialog by rememberSaveable {mutableStateOf(false)}
            val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
                musicPermissionAsked=true
                lifecycleScope.launch(Dispatchers.IO) {getPreferences(MODE_PRIVATE).edit {putBoolean("music_permission_asked",true)}}
                if(allowed)whenReady {transfers.scan()} else events.message.value="Доступ к музыке не разрешён. Можно выбрать отдельные файлы"
            }
            var notificationsAsked by rememberSaveable {mutableStateOf(false)}
            val notifications=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {allowed->
                if(!allowed)events.message.value="Статус загрузок доступен в библиотеке. Уведомления можно включить в настройках Android"
            }
            LaunchedEffect(events) {events.requestNotifications.collect {
                if(Build.VERSION.SDK_INT>=33 && !notificationsAsked && ContextCompat.checkSelfPermission(this@MainActivity,Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
                    notificationsAsked=true;notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }}
            val systemReducedMotion = rememberReducedMotion()
            CompositionLocalProvider(LocalSystemReduceMotion provides systemReducedMotion) {
            if(scanAccessDialog && ready) {
                val canRequest=shouldShowRequestPermissionRationale(musicPermission) || !musicPermissionAsked
                NeDotifyTheme(appearance,dark,null) {
                LiquidAlertDialog(onDismissRequest={scanAccessDialog=false},title={Text("Доступ к музыке")},
                    text={Text(if(canRequest)"Разрешите доступ к аудио, чтобы найти музыку в хранилище. Отдельные файлы можно выбрать без этого разрешения." else "Android больше не показывает запрос. Разрешите доступ к музыке в настройках приложения или выберите отдельные файлы.")},
                    confirmButton={WindowAction({
                        scanAccessDialog=false
                        if(canRequest) {
                            try {permission.launch(musicPermission)}
                            catch(_:Exception) {events.message.value="Не удалось запросить доступ к музыке"}
                        } else try {startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,"package:$packageName".toUri()))}
                        catch(_:Exception) {events.message.value="Не удалось открыть настройки Android"}
                    }){Text(if(canRequest)"Разрешить" else "Настройки Android")}},
                    dismissButton={WindowAction({scanAccessDialog=false}){Text("Отмена")}})
                }
            }
            val reducedMotion = systemReducedMotion || appearance.reduceMotion
            val homeReveal = animateFloatAsState(if (ready) 1f else 0f,
                if (reducedMotion || shouldShowColdSplash) snap() else tween(220, easing = LiquidEase), label = "startup-home")
            LaunchedEffect(ready, revealPhase) {
                if (ready && revealPhase != StartupRevealPhase.SPLASH && revealPhase != StartupRevealPhase.SPLASH_EXIT) {
                    window.setBackgroundDrawable(null)
                }
            }
            Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(
                LocalStartupRevealPhase provides revealPhase,
                LocalStartupContentAlpha provides startupContentAlpha.asState(),
                LocalStartupShowSkeleton provides showStartupSkeleton,
            ) {
            if (splashPartsSettled) {
            if(ready)MusicApp(home,library,search,downloads,settings,profile,lyrics,connections,transfers,playback,events,onImport={
                if(!documentsOpen) {
                    documentsOpen=true
                    try {documents.launch(arrayOf("audio/*"))}
                    catch(_:Exception) {documentsOpen=false;events.message.value="Не удалось открыть выбор аудиофайлов"}
                }
            },onScan={
                if(ContextCompat.checkSelfPermission(this@MainActivity,musicPermission)==PackageManager.PERMISSION_GRANTED)transfers.scan()
                else scanAccessDialog=true
            },onExportBackup={
                if(!backupPickerOpen && !transfers.backupBusy.value && transfers.backupPreview.value==null) {
                    backupPickerOpen=true
                    try {exportBackup.launch("NeDotify-library-${java.time.LocalDate.now()}.json")}
                    catch(_:Exception) {backupPickerOpen=false;events.message.value="Не удалось выбрать место для резервной копии"}
                }
            },onImportBackup={
                if(!backupPickerOpen && !transfers.backupBusy.value && transfers.backupPreview.value==null) {
                    backupPickerOpen=true
                    try {importBackup.launch(arrayOf("application/json","text/json","application/octet-stream"))}
                    catch(_:Exception) {backupPickerOpen=false;events.message.value="Не удалось открыть выбор резервной копии"}
                }
            },backupPickerOpen=backupPickerOpen,onImportDesktop={origin->
                if(!backupPickerOpen && !transfers.backupBusy.value && transfers.backupPreview.value==null) {
                    desktopOrigin=origin;backupPickerOpen=true
                    try {desktopImport.launch(arrayOf("application/vnd.sqlite3","application/x-sqlite3","application/octet-stream","*/*"))}
                    catch(_:Exception) {backupPickerOpen=false;events.message.value="Не удалось открыть выбор БД"}
                }
            }, onReopenWelcome = welcome::reopen,
                modifier = if (!shouldShowColdSplash) {
                    Modifier.graphicsLayer { alpha = .65f + .35f * homeReveal.value }
                } else {
                    Modifier
                })
            }
            }
            if (gate == WelcomeGateState.LOADING && ((revealPhase != StartupRevealPhase.SPLASH && revealPhase != StartupRevealPhase.SPLASH_EXIT) || startupError != null)) NeDotifyTheme(appearance, dark, null) {
                androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                    Column(verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        val error = startupError
                        if (error == null) BrandedSpinner()
                        else {
                            Text(error)
                            BrandedTextButton(welcome::load) { Text("Повторить") }
                        }
                    }
                }
            }
            draft?.let { current ->
                if (gate == WelcomeGateState.SHOW_WIZARD) WelcomeWizardScreen(welcome, current, welcomePermissions)
                else if (ready) Dialog(
                    onDismissRequest = welcome::skip,
                    properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
                ) { WelcomeWizardScreen(welcome, current, welcomePermissions, reopened = true, playback = playback) }
            }
            if ((revealPhase == StartupRevealPhase.SPLASH || revealPhase == StartupRevealPhase.SPLASH_EXIT) && startupError == null) {
                StartupSplashOverlay(
                    dataReady = gate != WelcomeGateState.LOADING,
                    logoExitAlpha = splashLogoExitAlpha.asState(),
                    backdropExitAlpha = splashBackdropExitAlpha.asState(),
                    onAnimationSettled = { splashPartsSettled = true },
                    onFinished = {
                        splashPartsSettled = true
                        if (revealPhase == StartupRevealPhase.SPLASH) {
                            revealPhase = StartupRevealPhase.SPLASH_EXIT
                        }
                    },
                )
            }
            }
            }
        }
    }
}
