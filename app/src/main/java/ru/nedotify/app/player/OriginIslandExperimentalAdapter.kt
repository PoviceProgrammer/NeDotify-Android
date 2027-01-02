package ru.nedotify.app.player

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import ru.nedotify.app.MainActivity
import ru.nedotify.app.R

/**
 * Snapshot of currently playing track metadata passed into [OriginIslandExperimentalAdapter].
 */
data class OriginIslandTrackSnapshot(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String = "",
)

/**
 * Lifecycle operations defined by Vivo's `notification.superx.operation` bundle extra.
 */
internal enum class OriginIslandOperation(val code: Int) {
    CREATE(0),
    UPDATE(1),
    END(2),
}

/**
 * Pure JVM-inspectable specification for an auxiliary `notification.superx.*` notification.
 */
internal data class OriginIslandPayloadSpec(
    val notificationId: Int,
    val channelId: String,
    val operation: OriginIslandOperation,
    val showNotify: Boolean,
    val template: Int,
    val scene: String,
    val title: String,
    val content: String,
    val capsuleTitle: String,
    val capsuleContent: String,
)

/**
 * Side-effect seam for posting and cancelling the auxiliary `notification.superx.*` notification.
 */
internal interface OriginIslandTransport {
    fun notifySuperX(spec: OriginIslandPayloadSpec)
    fun cancel(notificationId: Int)
}

/**
 * Android [NotificationManager] implementation of [OriginIslandTransport].
 *
 * Strictly isolated from Media3's `DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID`
 * (`1001`) by using [OriginIslandExperimentalAdapter.EXPERIMENTAL_NOTIFICATION_ID] (`1091`)
 * and its own low-importance channel.
 */
internal class AndroidOriginIslandTransport(
    private val context: Context,
) : OriginIslandTransport {
    private val notifications: NotificationManager?
        get() = context.getSystemService(NotificationManager::class.java)

    @Volatile
    private var channelCreated = false

    override fun notifySuperX(spec: OriginIslandPayloadSpec) {
        val manager = notifications ?: return
        ensureChannel(manager, spec.channelId)

        val clickIntent = PendingIntent.getActivity(
            context,
            CLICK_REQUEST_CODE,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val baseInfo = Bundle().apply {
            putParcelable(EXTRA_BASE_INFO_ICON, Icon.createWithResource(context, R.drawable.ic_notification_soneth))
            putCharSequence(EXTRA_BASE_INFO_TITLE, spec.title)
            putCharSequence(EXTRA_BASE_INFO_CONTENT, spec.content)
        }

        val capsule = Bundle().apply {
            putCharSequence(EXTRA_CAPSULE_TITLE, spec.capsuleTitle)
            putCharSequence(EXTRA_CAPSULE_CONTENT, spec.capsuleContent)
        }

        val extras = Bundle().apply {
            putInt(EXTRA_OPERATION, spec.operation.code)
            putBoolean(EXTRA_SHOW_NOTIFY, spec.showNotify)
            putInt(EXTRA_TEMPLATE, spec.template)
            putString(EXTRA_SCENE, spec.scene)
            putParcelable(EXTRA_CLICK_RESP, clickIntent)
            putBundle(EXTRA_BASE_INFOS, baseInfo)
            putBundle(EXTRA_CAPSULE, capsule)
        }

        val notification = Notification.Builder(context, spec.channelId)
            .setSmallIcon(R.drawable.ic_notification_soneth)
            .setContentTitle(spec.title)
            .setContentText(spec.content)
            .setContentIntent(clickIntent)
            .setOngoing(spec.operation != OriginIslandOperation.END)
            .setOnlyAlertOnce(true)
            .setExtras(extras)
            .build()

        manager.notify(spec.notificationId, notification)
    }

    override fun cancel(notificationId: Int) {
        notifications?.cancel(notificationId)
    }

    private fun ensureChannel(manager: NotificationManager, channelId: String) {
        if (channelCreated) return
        val channel = NotificationChannel(
            channelId,
            "Origin Island (эксперимент)",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Экспериментальная вспомогательная капсула для устройств vivo OriginOS"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
        channelCreated = true
    }

    private companion object {
        private const val CLICK_REQUEST_CODE = 1091
        private const val EXTRA_OPERATION = "notification.superx.operation"
        private const val EXTRA_SHOW_NOTIFY = "notification.superx.showNotify"
        private const val EXTRA_TEMPLATE = "notification.superx.template"
        private const val EXTRA_SCENE = "notification.superx.scene"
        private const val EXTRA_CLICK_RESP = "notification.superx.clickResp"
        private const val EXTRA_BASE_INFOS = "notification.superx.baseInfos"
        private const val EXTRA_BASE_INFO_ICON = "notification.superx.baseInfos.icon"
        private const val EXTRA_BASE_INFO_TITLE = "notification.superx.baseInfos.title"
        private const val EXTRA_BASE_INFO_CONTENT = "notification.superx.baseInfos.content"
        private const val EXTRA_CAPSULE = "notification.superx.capsule"
        private const val EXTRA_CAPSULE_TITLE = "notification.superx.capsule.title"
        private const val EXTRA_CAPSULE_CONTENT = "notification.superx.capsule.content"
    }
}

/**
 * Isolated, **disabled-by-default** experimental adapter for Vivo OriginOS `notification.superx.*`.
 *
 * Important constraints documented from research:
 * 1. On OriginOS 5/6, native media integration in `com.vivo.musicwidgetmix` is restricted to
 *    whitelisted package names; third-party apps cannot drive `OriginPlayer` without root hooks or
 *    package-name spoofing (neither of which this app does).
 * 2. `notification.superx.*` is Vivo's Live Activity / Atomic Island bundle protocol. Officially it
 *    requires Vivo Open Platform registration/scene approval, so unapproved local apps may have
 *    `superx` capsules filtered by SystemUI, and `superx` does not replace `MediaStyle` transport
 *    controls.
 * 3. Therefore this adapter MUST remain off by default (`enabled = false`), MUST use a separate
 *    notification ID ([EXPERIMENTAL_NOTIFICATION_ID] != Media3's `1001`), and MUST swallow any
 *    OEM notification errors cleanly so standard `MediaStyle` playback is never affected.
 */
class OriginIslandExperimentalAdapter internal constructor(
    private val capabilities: OemIslandCapabilities,
    private val hasNotificationPermission: () -> Boolean,
    private val transport: OriginIslandTransport,
    initialEnabled: Boolean = DEFAULT_ENABLED,
) {
    constructor(
        context: Context,
        capabilities: OemIslandCapabilities = OemIslandCompatibility.detect(),
        initialEnabled: Boolean = DEFAULT_ENABLED,
    ) : this(
        capabilities = capabilities,
        hasNotificationPermission = { hasPostNotificationsPermission(context) },
        transport = AndroidOriginIslandTransport(context.applicationContext),
        initialEnabled = initialEnabled,
    )

    var enabled: Boolean = initialEnabled
        private set

    var isActive: Boolean = false
        private set

    var lastError: String? = null
        private set

    private var hasPostedNotification: Boolean = false
    private var lastSnapshot: OriginIslandTrackSnapshot? = null
    private var lastPostedKey: String? = null

    fun canActivate(): Boolean =
        enabled &&
            capabilities.family == OemIslandFamily.VIVO_ORIGIN_OS &&
            capabilities.supportsExperimentalSuperX &&
            hasNotificationPermission()

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        if (!value) {
            endAndCancel()
        } else if (lastSnapshot != null) {
            // Do not auto-post without an explicit playing state update from the service.
            lastPostedKey = null
        }
    }

    fun onPlaybackChanged(snapshot: OriginIslandTrackSnapshot?, isPlaying: Boolean) {
        lastSnapshot = snapshot
        if (!canActivate()) {
            if (isActive) endAndCancel()
            return
        }
        if (!isPlaying || snapshot == null || snapshot.title.isBlank()) {
            if (isActive) endAndCancel()
            return
        }

        val artistText = snapshot.artist.ifBlank { FALLBACK_ARTIST }
        val key = "${snapshot.trackId}|${snapshot.title}|$artistText|1"
        if (isActive && lastPostedKey == key) return

        val operation = if (isActive) OriginIslandOperation.UPDATE else OriginIslandOperation.CREATE
        val spec = OriginIslandPayloadSpec(
            notificationId = EXPERIMENTAL_NOTIFICATION_ID,
            channelId = CHANNEL_ID,
            operation = operation,
            showNotify = false,
            template = TEMPLATE_CAPSULE,
            scene = SCENE_MUSIC,
            title = snapshot.title,
            content = artistText,
            capsuleTitle = snapshot.title,
            capsuleContent = artistText,
        )

        val posted = runCatching { transport.notifySuperX(spec) }
        if (posted.isSuccess) {
            hasPostedNotification = true
            isActive = true
            lastPostedKey = key
            lastError = null
        } else {
            lastError = posted.exceptionOrNull()?.message ?: "Origin Island update failed"
            isActive = false
            lastPostedKey = null
            runCatching { transport.cancel(EXPERIMENTAL_NOTIFICATION_ID) }
            hasPostedNotification = false
        }
    }

    fun onPlaybackError() {
        if (isActive) endAndCancel()
    }

    fun release() {
        endAndCancel()
        lastSnapshot = null
    }

    private fun endAndCancel() {
        if (!isActive && !hasPostedNotification) return
        if (isActive) {
            val snapshot = lastSnapshot
            val title = snapshot?.title?.takeIf { it.isNotBlank() } ?: FALLBACK_ARTIST
            val artist = snapshot?.artist?.takeIf { it.isNotBlank() } ?: FALLBACK_ARTIST
            val endSpec = OriginIslandPayloadSpec(
                notificationId = EXPERIMENTAL_NOTIFICATION_ID,
                channelId = CHANNEL_ID,
                operation = OriginIslandOperation.END,
                showNotify = false,
                template = TEMPLATE_CAPSULE,
                scene = SCENE_MUSIC,
                title = title,
                content = artist,
                capsuleTitle = title,
                capsuleContent = artist,
            )
            runCatching { transport.notifySuperX(endSpec) }
        }
        runCatching { transport.cancel(EXPERIMENTAL_NOTIFICATION_ID) }
        isActive = false
        hasPostedNotification = false
        lastPostedKey = null
    }

    companion object {
        const val DEFAULT_ENABLED = false
        const val MEDIA3_DEFAULT_NOTIFICATION_ID = 1001
        const val EXPERIMENTAL_NOTIFICATION_ID = 1091
        const val CHANNEL_ID = "origin-island-experimental"
        const val SCENE_MUSIC = "MUSIC"
        const val TEMPLATE_CAPSULE = 1
        private const val FALLBACK_ARTIST = "Soneth"

        internal fun hasPostNotificationsPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
    }
}
