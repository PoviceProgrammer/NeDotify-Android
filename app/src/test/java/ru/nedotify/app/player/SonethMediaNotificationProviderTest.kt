package ru.nedotify.app.player

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nedotify.app.R

@UnstableApi
class SonethMediaNotificationProviderTest {

    @Test
    fun `provider config uses single playback channel default id and monochrome small icon`() {
        val config = PlaybackNotificationConfig()
        assertEquals("playback", config.channelId)
        assertNotEquals("playback-start", config.channelId)
        assertNotEquals(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID, config.channelId)
        assertEquals(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, config.notificationId)
        assertEquals(R.string.playback_notification_channel, config.channelNameResId)
        assertEquals(R.drawable.ic_notification_soneth, config.smallIconResId)
        assertNotEquals(R.drawable.ic_nedotify, config.smallIconResId)
    }

    @Test
    fun `string resource ids for app name and playback channel are distinct`() {
        assertNotEquals(0, R.string.app_name)
        assertNotEquals(0, R.string.playback_notification_channel)
        assertNotEquals(R.string.app_name, R.string.playback_notification_channel)
    }

    @Test
    fun `provider delegates channel info and custom commands cleanly`() {
        val expectedInfo = MediaNotification.Provider.NotificationChannelInfo(
            SonethMediaNotificationProvider.CHANNEL_ID,
            "Воспроизведение",
        )
        var capturedAction: String? = null
        val fakeDelegate = object : MediaNotification.Provider {
            override fun createNotification(
                mediaSession: MediaSession,
                mediaButtonPreferences: ImmutableList<CommandButton>,
                actionFactory: MediaNotification.ActionFactory,
                onNotificationChangedCallback: MediaNotification.Provider.Callback,
            ): MediaNotification = error("unused in unit test")

            override fun handleCustomCommand(
                session: MediaSession,
                action: String,
                extras: Bundle,
            ): Boolean {
                capturedAction = action
                return true
            }

            override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
                expectedInfo
        }

        val provider = SonethMediaNotificationProvider(fakeDelegate)
        val info = provider.getNotificationChannelInfo()
        assertEquals("playback", info.id)
        assertEquals("Воспроизведение", info.name)
        assertEquals(SonethMediaNotificationProvider.CHANNEL_ID, provider.config.channelId)
        assertEquals(SonethMediaNotificationProvider.NOTIFICATION_ID, provider.config.notificationId)
        assertEquals(SonethMediaNotificationProvider.SMALL_ICON_RES, provider.config.smallIconResId)
        assertTrue(capturedAction == null)
    }
}
