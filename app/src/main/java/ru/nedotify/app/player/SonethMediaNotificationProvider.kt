package ru.nedotify.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import com.google.common.collect.ImmutableList
import ru.nedotify.app.R

/**
 * Immutable notification channel and icon configuration for Soneth playback notifications.
 */
@UnstableApi
data class PlaybackNotificationConfig(
    val channelId: String = CHANNEL_ID,
    val channelNameResId: Int = CHANNEL_NAME_RES,
    val notificationId: Int = NOTIFICATION_ID,
    val smallIconResId: Int = SMALL_ICON_RES,
) {
    companion object {
        const val CHANNEL_ID = "playback"
        const val NOTIFICATION_ID = DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID
        val CHANNEL_NAME_RES = R.string.playback_notification_channel
        val SMALL_ICON_RES = R.drawable.ic_notification_soneth
    }
}

/**
 * Configures Media3's [DefaultMediaNotificationProvider] with a single `"playback"` channel,
 * [DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID], and Soneth's monochrome status bar
 * small icon ([R.drawable.ic_notification_soneth]).
 *
 * Media3's [DefaultMediaNotificationProvider] provides `MediaStyle`, title/artist metadata,
 * largeIcon artwork loaded via the session's [CoilBitmapLoader], compact view actions, and
 * `VISIBILITY_PUBLIC`.
 */
@UnstableApi
class SonethMediaNotificationProvider internal constructor(
    private val delegate: MediaNotification.Provider,
    val config: PlaybackNotificationConfig = PlaybackNotificationConfig(),
) : MediaNotification.Provider {

    constructor(context: Context) : this(
        delegate = buildDefaultDelegate(context, PlaybackNotificationConfig()),
        config = PlaybackNotificationConfig(),
    )

    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification = delegate.createNotification(
        mediaSession,
        mediaButtonPreferences,
        actionFactory,
        onNotificationChangedCallback,
    )

    override fun handleCustomCommand(
        session: MediaSession,
        action: String,
        extras: Bundle,
    ): Boolean = delegate.handleCustomCommand(session, action, extras)

    override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
        delegate.getNotificationChannelInfo()

    companion object {
        const val CHANNEL_ID = PlaybackNotificationConfig.CHANNEL_ID
        const val NOTIFICATION_ID = PlaybackNotificationConfig.NOTIFICATION_ID
        val CHANNEL_NAME_RES = PlaybackNotificationConfig.CHANNEL_NAME_RES
        val SMALL_ICON_RES = PlaybackNotificationConfig.SMALL_ICON_RES

        private fun buildDefaultDelegate(
            context: Context,
            config: PlaybackNotificationConfig,
        ): DefaultMediaNotificationProvider =
            DefaultMediaNotificationProvider.Builder(context)
                .setChannelId(config.channelId)
                .setChannelName(config.channelNameResId)
                .setNotificationId(config.notificationId)
                .build()
                .apply { setSmallIcon(config.smallIconResId) }

        /**
         * Ensures the single `"playback"` notification channel exists before starting a temporary
         * foreground notification on Android 15+, avoiding a duplicate channel.
         */
        fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(CHANNEL_NAME_RES),
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }

        /**
         * Builds the transient foreground notification used while acquiring audio focus on Android 15+
         * on the same `"playback"` channel and [NOTIFICATION_ID] before Media3 posts its full
         * `MediaStyle` notification. When [session] and [metadata] are already known, attaches
         * [MediaStyleNotificationHelper.MediaStyle] and current track metadata immediately.
         */
        fun buildTemporaryForegroundNotification(
            context: Context,
            session: MediaSession? = null,
            metadata: MediaMetadata? = null,
        ): Notification {
            ensureChannel(context)
            val title = metadata?.title?.takeIf { it.isNotBlank() } ?: context.getString(R.string.app_name)
            val artist = metadata?.artist?.takeIf { it.isNotBlank() }
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(SMALL_ICON_RES)
                .setContentTitle(title)
                .apply {
                    if (artist != null) setContentText(artist)
                    if (session != null) setStyle(MediaStyleNotificationHelper.MediaStyle(session))
                }
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
    }
}
