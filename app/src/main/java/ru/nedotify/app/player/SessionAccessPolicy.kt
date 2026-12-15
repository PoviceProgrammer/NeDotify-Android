package ru.nedotify.app.player

import android.content.Context
import android.content.Intent
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.os.Process
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError

internal enum class SessionCallerTrust {
    IN_APP,
    TRUSTED_EXTERNAL,
    UNTRUSTED,
}

internal data class SessionCallerIdentity(
    val callerPackageName: String,
    val callerUid: Int,
    val isTrusted: Boolean,
    val isPackageNameVerified: Boolean,
    val isMediaNotificationController: Boolean = false,
)

internal data class ConnectionPolicy(
    val accepted: Boolean,
    val trust: SessionCallerTrust,
    val allowCustomCommands: Boolean,
    val allowSessionWriteCommands: Boolean,
    val allowQueueMutationCommands: Boolean,
    val allowReleaseCommand: Boolean,
)

internal sealed class CustomCommandDecision {
    data object Unsupported : CustomCommandDecision()
    data class Denied(val errorCode: Int) : CustomCommandDecision()
    data class Invalid(val errorCode: Int) : CustomCommandDecision()
    data class Allowed(val action: String, val trackId: String) : CustomCommandDecision()
}

internal data class IncomingMediaItemRequest(
    val mediaId: String,
    val uri: String? = null,
    val hasStartGenerationExtra: Boolean = false,
)

internal sealed class MediaItemsDecision {
    data class Allowed(
        val mediaIds: List<String>,
        val startGeneration: Long?,
    ) : MediaItemsDecision()

    data class Rejected(
        val errorCode: Int,
        val reason: String,
    ) : MediaItemsDecision()
}

/**
 * Pure authorization and sanitization policy for [PlaybackService]'s MediaSession.
 *
 * Keeping the core decisions independent of Android framework singletons allows
 * exhaustive JVM unit testing while providing thin Media3 adapters for the service.
 */
internal object SessionAccessPolicy {
    private val appCustomActions = setOf(
        START_WAVE_ACTION,
        SET_WAVE_MODE_ACTION,
        DETACH_OFFLINE_ACTION,
        REMOVE_TRACK_ACTION,
        PLAY_NEXT_ACTION,
        ADD_TO_QUEUE_ACTION,
        REMOVE_QUEUE_ROW_ACTION,
        UNDO_QUEUE_ROW_ACTION,
    )

    private val allowedInAppUriSchemes = setOf(
        "nedotify",
        "nedotify-offline",
        "content",
        "file",
    )

    fun classifyCaller(
        appPackageName: String,
        appUid: Int,
        caller: SessionCallerIdentity,
    ): SessionCallerTrust {
        if (caller.isMediaNotificationController) return SessionCallerTrust.IN_APP
        val matchesAppPackage = appPackageName.isNotBlank() && caller.callerPackageName == appPackageName
        val verifiedInApp = matchesAppPackage && (
            (caller.isPackageNameVerified && (caller.callerUid < 0 || appUid < 0 || caller.callerUid == appUid)) ||
                (caller.callerUid >= 0 && appUid >= 0 && caller.callerUid == appUid)
            )
        if (verifiedInApp) return SessionCallerTrust.IN_APP
        if (caller.isTrusted) return SessionCallerTrust.TRUSTED_EXTERNAL
        return SessionCallerTrust.UNTRUSTED
    }

    fun canGetSession(
        appPackageName: String,
        appUid: Int,
        caller: SessionCallerIdentity,
        controllerInfoTypeHint: String? = null,
    ): Boolean {
        if (classifyCaller(appPackageName, appUid, caller) != SessionCallerTrust.UNTRUSTED) {
            return true
        }
        // MediaSessionService binds a placeholder ControllerInfo for MediaBrowserService
        // and forwards the real remote caller to onConnect() via MediaSessionServiceLegacyStub.
        if (caller.callerPackageName == MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME) {
            return true
        }
        // Cold-start ACTION_MEDIA_BUTTON intents without an active notification controller
        // construct a fallback ControllerInfo tagged with ACTION_MEDIA_BUTTON; MediaButtonReceiver
        // itself is protected by android.permission.MEDIA_CONTENT_CONTROL in the manifest.
        return controllerInfoTypeHint == Intent.ACTION_MEDIA_BUTTON
    }

    fun connectionPolicy(trust: SessionCallerTrust): ConnectionPolicy = when (trust) {
        SessionCallerTrust.IN_APP -> ConnectionPolicy(
            accepted = true,
            trust = trust,
            allowCustomCommands = true,
            allowSessionWriteCommands = true,
            allowQueueMutationCommands = true,
            allowReleaseCommand = true,
        )
        SessionCallerTrust.TRUSTED_EXTERNAL -> ConnectionPolicy(
            accepted = true,
            trust = trust,
            allowCustomCommands = false,
            allowSessionWriteCommands = false,
            allowQueueMutationCommands = false,
            allowReleaseCommand = false,
        )
        SessionCallerTrust.UNTRUSTED -> ConnectionPolicy(
            accepted = false,
            trust = trust,
            allowCustomCommands = false,
            allowSessionWriteCommands = false,
            allowQueueMutationCommands = false,
            allowReleaseCommand = false,
        )
    }

    fun authorizeCustomCommand(
        trust: SessionCallerTrust,
        action: String,
        trackId: String?,
    ): CustomCommandDecision {
        if (action !in appCustomActions) return CustomCommandDecision.Unsupported
        if (trust != SessionCallerTrust.IN_APP) {
            return CustomCommandDecision.Denied(SessionError.ERROR_PERMISSION_DENIED)
        }
        if (action == START_WAVE_ACTION || action == SET_WAVE_MODE_ACTION || action == UNDO_QUEUE_ROW_ACTION) return CustomCommandDecision.Allowed(action, "")
        val normalizedId = trackId?.trim().orEmpty()
        if (normalizedId.isEmpty()) {
            return CustomCommandDecision.Invalid(SessionError.ERROR_BAD_VALUE)
        }
        return CustomCommandDecision.Allowed(action, normalizedId)
    }

    fun canResumePlayback(trust: SessionCallerTrust): Boolean =
        trust == SessionCallerTrust.IN_APP || trust == SessionCallerTrust.TRUSTED_EXTERNAL

    fun authorizeMediaItems(
        trust: SessionCallerTrust,
        items: List<IncomingMediaItemRequest>,
        allowEmpty: Boolean,
        requestedStartGeneration: Long?,
    ): MediaItemsDecision {
        if (trust != SessionCallerTrust.IN_APP) {
            return MediaItemsDecision.Rejected(
                SessionError.ERROR_PERMISSION_DENIED,
                "External controllers cannot modify the playback queue",
            )
        }
        if (items.isEmpty() && !allowEmpty) {
            return MediaItemsDecision.Rejected(
                SessionError.ERROR_BAD_VALUE,
                "Queue addition requires at least one track",
            )
        }
        for (item in items) {
            if (item.mediaId.isBlank()) {
                return MediaItemsDecision.Rejected(
                    SessionError.ERROR_BAD_VALUE,
                    "Track identifier must not be blank",
                )
            }
            val rawUri = item.uri?.trim()
            if (!rawUri.isNullOrEmpty()) {
                val scheme = extractUriScheme(rawUri)
                if (scheme == null || scheme !in allowedInAppUriSchemes) {
                    return MediaItemsDecision.Rejected(
                        SessionError.ERROR_BAD_VALUE,
                        "Unsupported media URI scheme",
                    )
                }
            }
        }
        val effectiveGeneration = if (trust == SessionCallerTrust.IN_APP) requestedStartGeneration else null
        return MediaItemsDecision.Allowed(
            mediaIds = items.map { it.mediaId },
            startGeneration = effectiveGeneration,
        )
    }

    /**
     * Validates incoming items against caller trust, ensuring external callers can never
     * inject arbitrary URIs (`content://`, `file://`, `https://`, etc.) or forge internal
     * `PLAYBACK_START_GENERATION` stamps even if queue endpoints are reached directly.
     */
    fun validateMediaItemsForResolution(
        trust: SessionCallerTrust,
        items: List<IncomingMediaItemRequest>,
        allowEmpty: Boolean,
        requestedStartGeneration: Long?,
    ): MediaItemsDecision {
        if (trust == SessionCallerTrust.UNTRUSTED) {
            return MediaItemsDecision.Rejected(
                SessionError.ERROR_PERMISSION_DENIED,
                "Untrusted controller",
            )
        }
        if (trust == SessionCallerTrust.TRUSTED_EXTERNAL) {
            if (items.isEmpty()) {
                return MediaItemsDecision.Rejected(
                    SessionError.ERROR_BAD_VALUE,
                    "External controllers cannot submit an empty queue",
                )
            }
            for (item in items) {
                if (item.mediaId.isBlank()) {
                    return MediaItemsDecision.Rejected(
                        SessionError.ERROR_BAD_VALUE,
                        "Track identifier must not be blank",
                    )
                }
                if (!item.uri.isNullOrBlank()) {
                    return MediaItemsDecision.Rejected(
                        SessionError.ERROR_PERMISSION_DENIED,
                        "External controllers cannot supply media URIs",
                    )
                }
            }
            return MediaItemsDecision.Allowed(
                mediaIds = items.map { it.mediaId },
                startGeneration = null,
            )
        }
        return authorizeMediaItems(trust, items, allowEmpty, requestedStartGeneration)
    }

    fun canHandleMediaButtonEvent(
        appPackageName: String,
        appUid: Int,
        caller: SessionCallerIdentity,
        controllerInfoTypeHint: String? = null,
        isLegacyController: Boolean = false,
        isTrustedByPlatform: Boolean = false,
    ): Boolean {
        if (classifyCaller(appPackageName, appUid, caller) != SessionCallerTrust.UNTRUSTED) {
            return true
        }
        if (isLegacyController && caller.callerUid >= 0 && isTrustedByPlatform) return true
        // Cold-start hardware/headset button routed through MediaButtonReceiver -> MediaSessionService.
        return caller.callerUid < 0 && controllerInfoTypeHint == Intent.ACTION_MEDIA_BUTTON
    }

    fun sanitizeResumptionPreviewItem(item: MediaItem): MediaItem {
        val safeUri = queueUri(item.mediaId, offline = false).toUri()
        val requestMetadata = item.requestMetadata.buildUpon().setExtras(null).build()
        return MediaItem.Builder()
            .setMediaId(item.mediaId)
            .setUri(safeUri)
            .setMediaMetadata(item.mediaMetadata)
            .setRequestMetadata(requestMetadata)
            .build()
    }

    internal fun extractUriScheme(rawUri: String): String? {
        val trimmed = rawUri.trim()
        val colonIndex = trimmed.indexOf(':')
        if (colonIndex <= 0) return null
        val candidate = trimmed.substring(0, colonIndex)
        if (!candidate[0].isLetter()) return null
        for (i in 1 until candidate.length) {
            val ch = candidate[i]
            if (!ch.isLetterOrDigit() && ch != '+' && ch != '-' && ch != '.') return null
        }
        return candidate.lowercase()
    }

    @OptIn(UnstableApi::class)
    fun identityOf(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): SessionCallerIdentity = SessionCallerIdentity(
        callerPackageName = controller.packageName,
        callerUid = controller.uid,
        isTrusted = controller.isTrusted,
        isPackageNameVerified = controller.isPackageNameVerified,
        isMediaNotificationController = session.isMediaNotificationController(controller),
    )

    @OptIn(UnstableApi::class)
    fun identityOf(controller: MediaSession.ControllerInfo): SessionCallerIdentity =
        SessionCallerIdentity(
            callerPackageName = controller.packageName,
            callerUid = controller.uid,
            isTrusted = controller.isTrusted,
            isPackageNameVerified = controller.isPackageNameVerified,
            isMediaNotificationController = false,
        )

    @OptIn(UnstableApi::class)
    fun canGetSession(
        appPackageName: String,
        controller: MediaSession.ControllerInfo,
        appUid: Int = Process.myUid(),
    ): Boolean = canGetSession(
        appPackageName = appPackageName,
        appUid = appUid,
        caller = identityOf(controller),
        controllerInfoTypeHint = controller.connectionHints.getString(
            MediaSessionService.CONNECTION_HINT_KEY_CONTROLLER_INFO_TYPE,
        ),
    )

    @OptIn(UnstableApi::class)
    fun classifyController(
        appPackageName: String,
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        appUid: Int = Process.myUid(),
    ): SessionCallerTrust = classifyCaller(
        appPackageName = appPackageName,
        appUid = appUid,
        caller = identityOf(session, controller),
    )

    @OptIn(UnstableApi::class)
    fun buildConnectionResult(
        appPackageName: String,
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        appUid: Int = Process.myUid(),
    ): MediaSession.ConnectionResult {
        val policy = connectionPolicy(classifyController(appPackageName, session, controller, appUid))
        if (!policy.accepted) return MediaSession.ConnectionResult.reject()

        val sessionCommands = if (policy.allowSessionWriteCommands) {
            MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().apply {
                if (policy.allowCustomCommands) {
                    add(DETACH_OFFLINE_COMMAND)
                    add(REMOVE_TRACK_COMMAND)
                    add(PLAY_NEXT_COMMAND)
                    add(ADD_TO_QUEUE_COMMAND)
                    add(REMOVE_QUEUE_ROW_COMMAND)
                    add(UNDO_QUEUE_ROW_COMMAND)
                    add(START_WAVE_COMMAND)
                    add(SET_WAVE_MODE_COMMAND)
                }
            }.build()
        } else {
            SessionCommands.EMPTY
        }

        val playerCommands = if (policy.allowQueueMutationCommands && policy.allowReleaseCommand) {
            MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
        } else {
            MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon().apply {
                if (!policy.allowQueueMutationCommands) {
                    remove(Player.COMMAND_SET_MEDIA_ITEM)
                    remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                    remove(Player.COMMAND_SET_PLAYLIST_METADATA)
                }
                if (!policy.allowReleaseCommand) {
                    remove(Player.COMMAND_RELEASE)
                }
            }.build()
        }

        return MediaSession.ConnectionResult.accept(sessionCommands, playerCommands)
    }

    @OptIn(UnstableApi::class)
    fun authorizeCustomCommand(
        appPackageName: String,
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        command: SessionCommand,
        args: Bundle,
        appUid: Int = Process.myUid(),
    ): CustomCommandDecision = authorizeCustomCommand(
        trust = classifyController(appPackageName, session, controller, appUid),
        action = command.customAction,
        trackId = args.getString(OFFLINE_TRACK_ID),
    )

    @OptIn(UnstableApi::class)
    fun authorizeMediaItems(
        appPackageName: String,
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        items: List<MediaItem>,
        allowEmpty: Boolean,
        appUid: Int = Process.myUid(),
    ): MediaItemsDecision {
        val trust = classifyController(appPackageName, session, controller, appUid)
        val requests = items.map { item ->
            IncomingMediaItemRequest(
                mediaId = item.mediaId,
                uri = item.localConfiguration?.uri?.toString(),
                hasStartGenerationExtra = listOf(item).playbackStartGeneration() != null,
            )
        }
        val requestedStartGeneration = items.playbackStartGeneration()
        return authorizeMediaItems(trust, requests, allowEmpty, requestedStartGeneration)
    }

    @OptIn(UnstableApi::class)
    fun canHandleMediaButtonEvent(
        context: Context,
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        appUid: Int = Process.myUid(),
    ): Boolean {
        val caller = identityOf(session, controller)
        val type = controller.connectionHints.getString(
            MediaSessionService.CONNECTION_HINT_KEY_CONTROLLER_INFO_TYPE,
        )
        if (canHandleMediaButtonEvent(context.packageName, appUid, caller, type)) return true
        val legacy = controller.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
        if (!legacy || caller.callerUid < 0 || caller.callerPackageName.isBlank()) return false

        // MediaSessionLegacyStub marks the media-button callback untrusted before
        // dispatching it. Ask Android using the package and UID from that callback.
        val remote = MediaSessionManager.RemoteUserInfo(caller.callerPackageName, -1, caller.callerUid)
        val trusted = context.getSystemService(MediaSessionManager::class.java)?.isTrustedForMediaControl(remote) == true
        return canHandleMediaButtonEvent(context.packageName, appUid, caller, type, legacy, trusted)
    }
}
