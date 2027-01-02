package ru.nedotify.app.player

import android.content.Intent
import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.LibraryRepository

class PlaybackForegroundControllerTest {
    private fun mediaButtonInput(
        keyCode: Int,
        keyAction: Int = KeyEvent.ACTION_DOWN,
        repeatCount: Int = 0,
        startId: Int = 1,
    ) = StartCommandInput(
        action = Intent.ACTION_MEDIA_BUTTON,
        keyAction = keyAction,
        keyCode = keyCode,
        keyRepeatCount = repeatCount,
        hasMedia3StartUid = false,
        isNullIntent = false,
        startId = startId,
    )

    private fun nonMediaInput(
        action: String? = "androidx.media3.session.CUSTOM_NOTIFICATION_ACTION",
        hasMedia3StartUid: Boolean = false,
        isNullIntent: Boolean = false,
        startId: Int = 1,
    ) = StartCommandInput(
        action = action,
        keyAction = null,
        keyCode = null,
        keyRepeatCount = 0,
        hasMedia3StartUid = hasMedia3StartUid,
        isNullIntent = isNullIntent,
        startId = startId,
    )

    @Test
    fun `timeout budget exceeds stream resolution budget`() {
        assertTrue(
            PlaybackForegroundController.DEFAULT_FOREGROUND_START_TIMEOUT_MS >
                LibraryRepository.RESOLUTION_BUDGET_MS,
        )
    }

    @Test
    fun `only foreground play media buttons request temporary foreground on cold start`() {
        for (keyCode in listOf(
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK,
        )) {
            val controller = PlaybackForegroundController()
            val input = mediaButtonInput(keyCode, startId = 7)

            val pre = controller.onStartCommandPreSuper(input)
            assertTrue("Expected temporary foreground for keyCode=$keyCode", pre.startTemporaryForeground)
            controller.onTemporaryForegroundAttempt(true)

            val post = controller.onStartCommandPostSuper(input, playWhenReady = false, hasMediaItems = false)
            assertNotNull(post.timeoutToken)
            assertEquals(PlaybackForegroundController.DEFAULT_FOREGROUND_START_TIMEOUT_MS, post.timeoutMs)
            assertFalse(post.stopServiceImmediately)
            assertTrue(post.returnSticky)
        }
    }

    @Test
    fun `navigation pause stop and custom actions while paused never start temporary foreground or stopSelf`() {
        val nonForegroundKeys = listOf(
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
        )

        for (keyCode in nonForegroundKeys) {
            val controller = PlaybackForegroundController()
            // Simulate a notification that was detached after 10 min pause.
            controller.onMedia3NotificationUpdate(startInForegroundRequired = true, hasMediaItems = true)
            controller.onMedia3NotificationUpdate(startInForegroundRequired = false, hasMediaItems = true)
            assertFalse(controller.isInForeground)

            val input = mediaButtonInput(keyCode, startId = 12)
            assertFalse(controller.onStartCommandPreSuper(input).startTemporaryForeground)

            val post = controller.onStartCommandPostSuper(input, playWhenReady = false, hasMediaItems = true)
            assertNull(post.timeoutToken)
            assertFalse(post.stopServiceImmediately)
            assertTrue(post.returnSticky)
            assertFalse(controller.temporaryForeground)
        }

        val controller = PlaybackForegroundController()
        val customInput = nonMediaInput(startId = 15)
        assertFalse(controller.onStartCommandPreSuper(customInput).startTemporaryForeground)
        val post = controller.onStartCommandPostSuper(customInput, playWhenReady = false, hasMediaItems = true)
        assertNull(post.timeoutToken)
        assertFalse(post.stopServiceImmediately)
        assertTrue(post.returnSticky)
    }

    @Test
    fun `repeated or key-up media buttons and media3 startSelfIntent do not trigger temporary foreground`() {
        val controller = PlaybackForegroundController()

        val keyUp = mediaButtonInput(KeyEvent.KEYCODE_MEDIA_PLAY, keyAction = KeyEvent.ACTION_UP)
        assertFalse(controller.onStartCommandPreSuper(keyUp).startTemporaryForeground)
        assertNull(controller.onStartCommandPostSuper(keyUp, playWhenReady = false, hasMediaItems = false).timeoutToken)

        val repeat = mediaButtonInput(KeyEvent.KEYCODE_MEDIA_PLAY, repeatCount = 1)
        assertFalse(controller.onStartCommandPreSuper(repeat).startTemporaryForeground)
        assertNull(controller.onStartCommandPostSuper(repeat, playWhenReady = false, hasMediaItems = false).timeoutToken)

        val selfIntent = nonMediaInput(action = null, hasMedia3StartUid = true)
        assertFalse(controller.onStartCommandPreSuper(selfIntent).startTemporaryForeground)
        val selfPost = controller.onStartCommandPostSuper(selfIntent, playWhenReady = false, hasMediaItems = false)
        assertFalse(selfPost.stopServiceImmediately)
        assertNull(selfPost.timeoutToken)
    }

    @Test
    fun `media3 takeover clears temporary foreground and cancels pending timeout`() {
        val controller = PlaybackForegroundController()
        val input = mediaButtonInput(KeyEvent.KEYCODE_MEDIA_PLAY, startId = 3)

        assertTrue(controller.onStartCommandPreSuper(input).startTemporaryForeground)
        controller.onTemporaryForegroundAttempt(true)
        val post = controller.onStartCommandPostSuper(input, playWhenReady = false, hasMediaItems = false)
        val token = requireNotNull(post.timeoutToken)

        // An unrelated idle update during cold-start resolution must not clear temporary foreground.
        assertFalse(controller.onMedia3NotificationUpdate(startInForegroundRequired = false, hasMediaItems = false))
        assertTrue(controller.temporaryForeground)

        // Once Media3 promotes the real MediaStyle notification, temporary ownership ends.
        assertTrue(controller.onMedia3NotificationUpdate(startInForegroundRequired = true, hasMediaItems = true))
        assertFalse(controller.temporaryForeground)
        assertTrue(controller.isInForeground)

        // Even if the user pauses shortly after, the old timeout token is stale and must not remove the notification.
        assertFalse(controller.onMedia3NotificationUpdate(startInForegroundRequired = false, hasMediaItems = true))
        assertNull(controller.onTimeout(token, playWhenReady = false, hasMediaItems = true))
    }

    @Test
    fun `android 15 audio focus re-acquires temporary foreground after media3 detaches on pause timeout`() {
        val controller = PlaybackForegroundController()
        controller.onMedia3NotificationUpdate(startInForegroundRequired = true, hasMediaItems = true)
        assertTrue(controller.prepareForAudioFocus(sdkInt = 35).ready)

        // Media3 detaches foreground after userEngagedTimeoutMs (while its own isPlaybackOngoing stays true).
        controller.onMedia3NotificationUpdate(startInForegroundRequired = false, hasMediaItems = true)
        assertFalse(controller.isInForeground)

        // Below Android 15 does not require foreground promotion at focus request time.
        assertTrue(controller.prepareForAudioFocus(sdkInt = 34).ready)

        // Android 15+ must promote back to temporary foreground before requesting focus.
        val focusPlan = controller.prepareForAudioFocus(sdkInt = 35)
        assertFalse(focusPlan.ready)
        assertTrue(focusPlan.startTemporaryForeground)
        assertNotNull(focusPlan.timeoutToken)
        controller.onTemporaryForegroundAttempt(true)
        assertTrue(controller.temporaryForeground)

        // If focus is denied, temporary foreground detaches (never REMOVE) so the MediaStyle notification survives.
        val release = requireNotNull(controller.releaseTemporaryForeground(hasMediaItems = true))
        assertEquals(StopForegroundMode.DETACH, release.stopMode)
        assertTrue(release.refreshNotification)
        assertNull(release.stopStartId)
    }

    @Test
    fun `media3 foreground start failure clears tracked foreground state`() {
        val controller = PlaybackForegroundController()
        controller.onMedia3NotificationUpdate(startInForegroundRequired = true, hasMediaItems = true)
        assertTrue(controller.isInForeground)

        controller.onMedia3ForegroundStartFailed()
        assertFalse(controller.isInForeground)

        val focusPlan = controller.prepareForAudioFocus(sdkInt = 35)
        assertTrue(focusPlan.startTemporaryForeground)
    }

    @Test
    fun `cold start timeout with empty queue removes placeholder and stops startId`() {
        val controller = PlaybackForegroundController()
        val input = mediaButtonInput(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, startId = 9)

        assertTrue(controller.onStartCommandPreSuper(input).startTemporaryForeground)
        controller.onTemporaryForegroundAttempt(true)
        val post = controller.onStartCommandPostSuper(input, playWhenReady = false, hasMediaItems = false)

        val timeoutPlan = requireNotNull(
            controller.onTimeout(
                token = requireNotNull(post.timeoutToken),
                playWhenReady = false,
                hasMediaItems = false,
            ),
        )
        assertEquals(StopForegroundMode.REMOVE, timeoutPlan.stopMode)
        assertFalse(timeoutPlan.refreshNotification)
        assertEquals(9, timeoutPlan.stopStartId)
    }

    @Test
    fun `timeout when queue was restored during resolution detaches without stopping service`() {
        val controller = PlaybackForegroundController()
        val input = mediaButtonInput(KeyEvent.KEYCODE_MEDIA_PLAY, startId = 11)

        assertTrue(controller.onStartCommandPreSuper(input).startTemporaryForeground)
        controller.onTemporaryForegroundAttempt(true)
        val post = controller.onStartCommandPostSuper(input, playWhenReady = false, hasMediaItems = false)

        val timeoutPlan = requireNotNull(
            controller.onTimeout(
                token = requireNotNull(post.timeoutToken),
                playWhenReady = false,
                hasMediaItems = true,
            ),
        )
        assertEquals(StopForegroundMode.DETACH, timeoutPlan.stopMode)
        assertTrue(timeoutPlan.refreshNotification)
        assertNull(timeoutPlan.stopStartId)
    }

    @Test
    fun `newer foreground play supersedes earlier timeout token`() {
        val controller = PlaybackForegroundController()
        val first = mediaButtonInput(KeyEvent.KEYCODE_MEDIA_PLAY, startId = 1)
        assertTrue(controller.onStartCommandPreSuper(first).startTemporaryForeground)
        controller.onTemporaryForegroundAttempt(true)
        val firstToken = requireNotNull(
            controller.onStartCommandPostSuper(first, playWhenReady = false, hasMediaItems = false).timeoutToken,
        )

        val second = mediaButtonInput(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, startId = 2)
        assertFalse(controller.onStartCommandPreSuper(second).startTemporaryForeground)
        val secondToken = requireNotNull(
            controller.onStartCommandPostSuper(second, playWhenReady = false, hasMediaItems = false).timeoutToken,
        )
        assertNotEquals(firstToken, secondToken)

        assertNull(controller.onTimeout(firstToken, playWhenReady = false, hasMediaItems = false))
        assertTrue(controller.temporaryForeground)

        val release = requireNotNull(controller.onTimeout(secondToken, playWhenReady = false, hasMediaItems = false))
        assertEquals(2, release.stopStartId)
    }

    @Test
    fun `failed startForeground attempt does not mark temporary foreground or schedule timeout`() {
        val controller = PlaybackForegroundController()
        val input = mediaButtonInput(KeyEvent.KEYCODE_MEDIA_PLAY, startId = 4)

        assertTrue(controller.onStartCommandPreSuper(input).startTemporaryForeground)
        controller.onTemporaryForegroundAttempt(false)
        assertFalse(controller.temporaryForeground)

        val post = controller.onStartCommandPostSuper(input, playWhenReady = false, hasMediaItems = false)
        assertNull(post.timeoutToken)
        assertFalse(post.stopServiceImmediately)
    }

    @Test
    fun `null intent stops only when completely idle`() {
        val idle = PlaybackForegroundController()
        val idlePost = idle.onStartCommandPostSuper(
            nonMediaInput(action = null, isNullIntent = true, startId = 5),
            playWhenReady = false,
            hasMediaItems = false,
        )
        assertTrue(idlePost.stopServiceImmediately)
        assertFalse(idlePost.returnSticky)

        val withQueue = PlaybackForegroundController()
        val queuePost = withQueue.onStartCommandPostSuper(
            nonMediaInput(action = null, isNullIntent = true, startId = 6),
            playWhenReady = false,
            hasMediaItems = true,
        )
        assertFalse(queuePost.stopServiceImmediately)
        assertTrue(queuePost.returnSticky)
    }

    @Test
    fun `onDestroy release always removes temporary foreground without refreshing notification`() {
        val controller = PlaybackForegroundController()
        val input = mediaButtonInput(KeyEvent.KEYCODE_HEADSETHOOK, startId = 8)
        controller.onStartCommandPreSuper(input)
        controller.onTemporaryForegroundAttempt(true)

        val destroyPlan = requireNotNull(
            controller.releaseTemporaryForeground(hasMediaItems = true, isDestroying = true),
        )
        assertEquals(StopForegroundMode.REMOVE, destroyPlan.stopMode)
        assertFalse(destroyPlan.refreshNotification)
        assertFalse(controller.isInForeground)
    }

    @Test
    fun `task removal keeps service alive only while playing non-empty queue`() {
        val controller = PlaybackForegroundController()
        assertFalse(controller.shouldStopOnTaskRemoved(playWhenReady = true, hasMediaItems = true))
        assertTrue(controller.shouldStopOnTaskRemoved(playWhenReady = false, hasMediaItems = true))
        assertTrue(controller.shouldStopOnTaskRemoved(playWhenReady = true, hasMediaItems = false))
    }
}
