package ru.nedotify.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

internal data class WelcomePermissions(
    val audioGranted: Boolean,
    val audioSettings: Boolean,
    val notificationsGranted: Boolean,
    val notificationSettings: Boolean,
    val requestAudio: () -> Unit,
    val requestNotifications: () -> Unit,
)

@Composable
internal fun rememberWelcomePermissions(
    activity: ComponentActivity,
    audioPermission: String,
    askedBefore: Boolean,
    onError: (String) -> Unit,
): WelcomePermissions {
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED
    fun notificationsEnabled() = NotificationManagerCompat.from(activity).areNotificationsEnabled()
    val notificationPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
    var audioAsked by rememberSaveable { mutableStateOf(false) }
    var notificationsAsked by rememberSaveable { mutableStateOf(false) }
    var audioGranted by remember { mutableStateOf(granted(audioPermission)) }
    var notificationsGranted by remember { mutableStateOf(notificationsEnabled()) }
    val audio = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        audioAsked = true
        audioGranted = allowed
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        notificationsAsked = true
        notificationsGranted = allowed
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, activity, audioPermission) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                audioGranted = granted(audioPermission)
                notificationsGranted = notificationsEnabled()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val audioSettings = !audioGranted && (askedBefore || audioAsked) &&
        !activity.shouldShowRequestPermissionRationale(audioPermission)
    val notificationSettings = notificationPermission == null || (!notificationsGranted && notificationsAsked &&
        !activity.shouldShowRequestPermissionRationale(notificationPermission))
    fun openSettings() = activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        "package:${activity.packageName}".toUri()))
    return WelcomePermissions(audioGranted, audioSettings, notificationsGranted, notificationSettings,
        requestAudio = {
            try { if (audioSettings) openSettings() else audio.launch(audioPermission) }
            catch (_: Exception) { onError("Не удалось запросить доступ к аудиофайлам") }
        },
        requestNotifications = {
            try { if (notificationSettings) openSettings() else notificationPermission?.let(notifications::launch) }
            catch (_: Exception) { onError("Не удалось открыть настройки уведомлений") }
        },
    )
}
