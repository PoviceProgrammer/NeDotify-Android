package ru.nedotify.app.player

import android.content.Intent
import android.view.KeyEvent

internal enum class StopForegroundMode {
    NONE,
    DETACH,
    REMOVE,
}

internal data class StartCommandInput(
    val action: String?,
    val keyAction: Int?,
    val keyCode: Int?,
    val keyRepeatCount: Int,
    val hasMedia3StartUid: Boolean,
    val isNullIntent: Boolean,
    val startId: Int,
) {
    /**
     * Only Play / Play-Pause / HeadsetHook are ever dispatched via `startForegroundService`
     * by Media3 (`MediaButtonReceiver` on API 26+ and `PlaybackPendingIntentBuilder` for
     * `COMMAND_PLAY_PAUSE`). Navigation/pause/stop buttons use `PendingIntent.getService`
     * and must not clobber an existing notification with a temporary placeholder.
     */
    fun isForegroundMediaButton(): Boolean =
        action == Intent.ACTION_MEDIA_BUTTON &&
            keyAction == KeyEvent.ACTION_DOWN &&
            keyRepeatCount == 0 &&
            keyCode in FOREGROUND_MEDIA_BUTTON_KEYS

    companion object {
        private val FOREGROUND_MEDIA_BUTTON_KEYS = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK,
        )
    }
}

internal data class PreStartCommandPlan(
    val startTemporaryForeground: Boolean,
)

internal data class PostStartCommandPlan(
    val timeoutToken: Long?,
    val timeoutMs: Long,
    val stopServiceImmediately: Boolean,
    val returnSticky: Boolean,
)

internal data class FocusForegroundPlan(
    val ready: Boolean,
    val startTemporaryForeground: Boolean,
    val timeoutToken: Long?,
    val timeoutMs: Long,
)

internal data class ReleaseForegroundPlan(
    val stopMode: StopForegroundMode,
    val refreshNotification: Boolean,
    val stopStartId: Int? = null,
)

/**
 * Coordinates temporary foreground ownership around Media3's [androidx.media3.session.MediaSessionService].
 *
 * Media3 1.11.1's `MediaNotificationManager.startedInForeground` (`isPlaybackOngoing`) is never
 * reset to `false` when `stopForeground` is called after `userEngagedTimeoutMs` or notification
 * removal. This controller tracks actual foreground ownership via `onUpdateNotification` and
 * ensures:
 * - Only foreground-started media buttons (`PLAY`, `PLAY_PAUSE`, `HEADSETHOOK`) acquire
 *   temporary foreground when the service is not already in foreground.
 * - Non-foreground transport actions (`NEXT`, `PREVIOUS`, `PAUSE`, custom actions) never
 *   overwrite Media3's notification or schedule `stopSelf` while paused.
 * - Media3 takeover (`startInForegroundRequired = true` with media items) clears temporary
 *   foreground ownership and invalidates any pending timeout.
 * - Timeout budget exceeds `LibraryRepository.RESOLUTION_BUDGET_MS` (15 s) so slow cold-start
 *   stream resolution is never killed mid-flight.
 * - Releasing temporary foreground never calls `STOP_FOREGROUND_REMOVE` while a Media3
 *   notification or queue exists.
 */
internal class PlaybackForegroundController(
    private val timeoutMs: Long = DEFAULT_FOREGROUND_START_TIMEOUT_MS,
) {
    private var media3InForeground = false
    private var hasMediaNotification = false
    private var activeToken = 0L
    private var stopSelfOnTimeoutStartId: Int? = null

    var temporaryForeground: Boolean = false
        private set

    val isInForeground: Boolean
        get() = media3InForeground || temporaryForeground

    fun onStartCommandPreSuper(input: StartCommandInput): PreStartCommandPlan =
        PreStartCommandPlan(
            startTemporaryForeground = !isInForeground && input.isForegroundMediaButton(),
        )

    fun onTemporaryForegroundAttempt(started: Boolean) {
        if (started) {
            temporaryForeground = true
        }
    }

    fun onStartCommandPostSuper(
        input: StartCommandInput,
        playWhenReady: Boolean,
        hasMediaItems: Boolean,
    ): PostStartCommandPlan {
        if (input.isNullIntent) {
            val stopIdleStickyRestart = !isInForeground && !playWhenReady && !hasMediaItems
            return PostStartCommandPlan(
                timeoutToken = null,
                timeoutMs = 0L,
                stopServiceImmediately = stopIdleStickyRestart,
                returnSticky = !stopIdleStickyRestart,
            )
        }

        if (input.hasMedia3StartUid || !input.isForegroundMediaButton()) {
            return PostStartCommandPlan(
                timeoutToken = null,
                timeoutMs = 0L,
                stopServiceImmediately = false,
                returnSticky = true,
            )
        }

        if (media3InForeground) {
            return PostStartCommandPlan(
                timeoutToken = null,
                timeoutMs = 0L,
                stopServiceImmediately = false,
                returnSticky = true,
            )
        }

        if (!temporaryForeground) {
            return PostStartCommandPlan(
                timeoutToken = null,
                timeoutMs = 0L,
                stopServiceImmediately = false,
                returnSticky = true,
            )
        }

        activeToken++
        stopSelfOnTimeoutStartId = if (!playWhenReady && !hasMediaItems) input.startId else null
        return PostStartCommandPlan(
            timeoutToken = activeToken,
            timeoutMs = timeoutMs,
            stopServiceImmediately = false,
            returnSticky = true,
        )
    }

    fun prepareForAudioFocus(sdkInt: Int): FocusForegroundPlan {
        if (sdkInt < ANDROID_15_API_LEVEL || isInForeground) {
            return FocusForegroundPlan(
                ready = true,
                startTemporaryForeground = false,
                timeoutToken = null,
                timeoutMs = 0L,
            )
        }
        activeToken++
        return FocusForegroundPlan(
            ready = false,
            startTemporaryForeground = true,
            timeoutToken = activeToken,
            timeoutMs = timeoutMs,
        )
    }

    /**
     * Updates tracked Media3 foreground/notification ownership.
     *
     * Returns `true` when Media3 took over foreground from an active temporary foreground
     * state so the caller can cancel its scheduled timeout job.
     */
    fun onMedia3NotificationUpdate(
        startInForegroundRequired: Boolean,
        hasMediaItems: Boolean,
    ): Boolean {
        if (!hasMediaItems) {
            media3InForeground = false
            hasMediaNotification = false
            return false
        }

        hasMediaNotification = true
        if (startInForegroundRequired) {
            val tookOverTemporary = temporaryForeground
            media3InForeground = true
            temporaryForeground = false
            stopSelfOnTimeoutStartId = null
            activeToken++
            return tookOverTemporary
        }

        // Media3 detaches foreground (STOP_FOREGROUND_DETACH) after userEngagedTimeoutMs,
        // while keeping the notification posted. Only clear media3InForeground here;
        // an active temporaryForeground waiting on a cold Play must keep running.
        media3InForeground = false
        return false
    }

    fun onMedia3ForegroundStartFailed() {
        media3InForeground = false
    }

    fun onTimeout(
        token: Long,
        playWhenReady: Boolean,
        hasMediaItems: Boolean,
    ): ReleaseForegroundPlan? {
        if (token != activeToken || !temporaryForeground) {
            return null
        }
        temporaryForeground = false
        val stopId = if (!media3InForeground && !playWhenReady && !hasMediaItems) {
            stopSelfOnTimeoutStartId
        } else {
            null
        }
        stopSelfOnTimeoutStartId = null
        if (media3InForeground) {
            return null
        }
        val preserveNotification = hasMediaItems || hasMediaNotification
        return ReleaseForegroundPlan(
            stopMode = if (preserveNotification) StopForegroundMode.DETACH else StopForegroundMode.REMOVE,
            refreshNotification = hasMediaItems,
            stopStartId = stopId,
        )
    }

    fun releaseTemporaryForeground(
        hasMediaItems: Boolean,
        isDestroying: Boolean = false,
    ): ReleaseForegroundPlan? {
        activeToken++
        stopSelfOnTimeoutStartId = null
        if (isDestroying) {
            media3InForeground = false
            hasMediaNotification = false
        }
        if (!temporaryForeground) {
            return null
        }
        temporaryForeground = false
        if (media3InForeground) {
            return null
        }
        val preserveNotification = !isDestroying && (hasMediaItems || hasMediaNotification)
        return ReleaseForegroundPlan(
            stopMode = if (preserveNotification) StopForegroundMode.DETACH else StopForegroundMode.REMOVE,
            refreshNotification = !isDestroying && hasMediaItems,
            stopStartId = null,
        )
    }

    fun shouldStopOnTaskRemoved(
        playWhenReady: Boolean,
        hasMediaItems: Boolean,
    ): Boolean = !playWhenReady || !hasMediaItems

    companion object {
        const val DEFAULT_FOREGROUND_START_TIMEOUT_MS = 20_000L
        private const val ANDROID_15_API_LEVEL = 35
    }
}
