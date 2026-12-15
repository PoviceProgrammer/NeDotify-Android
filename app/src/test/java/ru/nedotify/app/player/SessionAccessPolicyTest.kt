package ru.nedotify.app.player

import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionAccessPolicyTest {
    private val appPkg = "ru.nedotify.app"
    private val appUid = 10240

    private val inAppCaller = SessionCallerIdentity(
        callerPackageName = appPkg,
        callerUid = appUid,
        isTrusted = true,
        isPackageNameVerified = true,
    )

    private val trustedExternalCaller = SessionCallerIdentity(
        callerPackageName = "com.android.systemui",
        callerUid = 1000,
        isTrusted = true,
        isPackageNameVerified = true,
    )

    private val trustedOemWatchCaller = SessionCallerIdentity(
        callerPackageName = "com.google.android.wearable.app",
        callerUid = 10112,
        isTrusted = true,
        isPackageNameVerified = true,
    )

    private val untrustedCaller = SessionCallerIdentity(
        callerPackageName = "com.evil.player",
        callerUid = 10999,
        isTrusted = false,
        isPackageNameVerified = true,
    )

    @Test
    fun `caller classification distinguishes in-app, trusted external, and spoofed callers`() {
        assertEquals(
            SessionCallerTrust.IN_APP,
            SessionAccessPolicy.classifyCaller(appPkg, appUid, inAppCaller),
        )
        assertEquals(
            SessionCallerTrust.IN_APP,
            SessionAccessPolicy.classifyCaller(
                appPkg,
                appUid,
                SessionCallerIdentity("com.android.systemui", 1000, isTrusted = true, isPackageNameVerified = true, isMediaNotificationController = true),
            ),
        )
        // Legacy API 31-32 same-UID controller does not set isPackageNameVerified=true.
        assertEquals(
            SessionCallerTrust.IN_APP,
            SessionAccessPolicy.classifyCaller(
                appPkg,
                appUid,
                SessionCallerIdentity(appPkg, appUid, isTrusted = true, isPackageNameVerified = false),
            ),
        )
        // Spoofed app package name with uid=-1 and unverified package must NOT be treated as IN_APP.
        assertEquals(
            SessionCallerTrust.UNTRUSTED,
            SessionAccessPolicy.classifyCaller(
                appPkg,
                appUid,
                SessionCallerIdentity(appPkg, -1, isTrusted = false, isPackageNameVerified = false),
            ),
        )
        // Foreign UID claiming the app's package name must NOT be treated as IN_APP.
        assertEquals(
            SessionCallerTrust.UNTRUSTED,
            SessionAccessPolicy.classifyCaller(
                appPkg,
                appUid,
                SessionCallerIdentity(appPkg, 10999, isTrusted = false, isPackageNameVerified = false),
            ),
        )
        assertEquals(
            SessionCallerTrust.TRUSTED_EXTERNAL,
            SessionAccessPolicy.classifyCaller(appPkg, appUid, trustedExternalCaller),
        )
        assertEquals(
            SessionCallerTrust.TRUSTED_EXTERNAL,
            SessionAccessPolicy.classifyCaller(appPkg, appUid, trustedOemWatchCaller),
        )
        assertEquals(
            SessionCallerTrust.UNTRUSTED,
            SessionAccessPolicy.classifyCaller(appPkg, appUid, untrustedCaller),
        )
    }

    @Test
    fun `onGetSession blocks untrusted IPC controllers while keeping legacy and media button bridges`() {
        assertTrue(SessionAccessPolicy.canGetSession(appPkg, appUid, inAppCaller))
        assertTrue(SessionAccessPolicy.canGetSession(appPkg, appUid, trustedExternalCaller))
        assertFalse(SessionAccessPolicy.canGetSession(appPkg, appUid, untrustedCaller))
        assertFalse(
            SessionAccessPolicy.canGetSession(
                appPkg,
                appUid,
                SessionCallerIdentity(appPkg, -1, isTrusted = false, isPackageNameVerified = false),
            ),
        )
        assertTrue(
            SessionAccessPolicy.canGetSession(
                appPkg,
                appUid,
                SessionCallerIdentity(MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME, -1, isTrusted = false, isPackageNameVerified = false),
            ),
        )
        assertTrue(
            SessionAccessPolicy.canGetSession(
                appPkg,
                appUid,
                SessionCallerIdentity(appPkg, -1, isTrusted = false, isPackageNameVerified = false),
                controllerInfoTypeHint = Intent.ACTION_MEDIA_BUTTON,
            ),
        )
    }

    @Test
    fun `connection policy scopes commands strictly by caller trust`() {
        val inApp = SessionAccessPolicy.connectionPolicy(SessionCallerTrust.IN_APP)
        assertTrue(inApp.accepted)
        assertTrue(inApp.allowCustomCommands)
        assertTrue(inApp.allowSessionWriteCommands)
        assertTrue(inApp.allowQueueMutationCommands)
        assertTrue(inApp.allowReleaseCommand)

        val external = SessionAccessPolicy.connectionPolicy(SessionCallerTrust.TRUSTED_EXTERNAL)
        assertTrue(external.accepted)
        assertFalse(external.allowCustomCommands)
        assertFalse(external.allowSessionWriteCommands)
        assertFalse(external.allowQueueMutationCommands)
        assertFalse(external.allowReleaseCommand)

        val untrusted = SessionAccessPolicy.connectionPolicy(SessionCallerTrust.UNTRUSTED)
        assertFalse(untrusted.accepted)
        assertFalse(untrusted.allowCustomCommands)
        assertFalse(untrusted.allowSessionWriteCommands)
        assertFalse(untrusted.allowQueueMutationCommands)
        assertFalse(untrusted.allowReleaseCommand)
    }

    @Test
    fun `custom commands are restricted to in-app controllers with non-blank track ids`() {
        for (action in listOf(DETACH_OFFLINE_ACTION, REMOVE_TRACK_ACTION, PLAY_NEXT_ACTION, ADD_TO_QUEUE_ACTION, REMOVE_QUEUE_ROW_ACTION)) {
            assertEquals(
                CustomCommandDecision.Allowed(action, "soundcloud:123"),
                SessionAccessPolicy.authorizeCustomCommand(SessionCallerTrust.IN_APP, action, " soundcloud:123 "),
            )
            assertEquals(
                CustomCommandDecision.Invalid(SessionError.ERROR_BAD_VALUE),
                SessionAccessPolicy.authorizeCustomCommand(SessionCallerTrust.IN_APP, action, "  "),
            )
            assertEquals(
                CustomCommandDecision.Invalid(SessionError.ERROR_BAD_VALUE),
                SessionAccessPolicy.authorizeCustomCommand(SessionCallerTrust.IN_APP, action, null),
            )
            assertEquals(
                CustomCommandDecision.Denied(SessionError.ERROR_PERMISSION_DENIED),
                SessionAccessPolicy.authorizeCustomCommand(SessionCallerTrust.TRUSTED_EXTERNAL, action, "soundcloud:123"),
            )
            assertEquals(
                CustomCommandDecision.Denied(SessionError.ERROR_PERMISSION_DENIED),
                SessionAccessPolicy.authorizeCustomCommand(SessionCallerTrust.UNTRUSTED, action, "soundcloud:123"),
            )
        }
        assertEquals(CustomCommandDecision.Allowed(UNDO_QUEUE_ROW_ACTION, ""),
            SessionAccessPolicy.authorizeCustomCommand(SessionCallerTrust.IN_APP, UNDO_QUEUE_ROW_ACTION, null))
        assertEquals(CustomCommandDecision.Denied(SessionError.ERROR_PERMISSION_DENIED),
            SessionAccessPolicy.authorizeCustomCommand(SessionCallerTrust.TRUSTED_EXTERNAL, UNDO_QUEUE_ROW_ACTION, null))
        assertEquals(
            CustomCommandDecision.Unsupported,
            SessionAccessPolicy.authorizeCustomCommand(SessionCallerTrust.IN_APP, "com.evil.UNKNOWN", "soundcloud:123"),
        )
    }

    @Test
    fun `queue mutation rejects external and untrusted callers while validating in-app items`() {
        val validInAppItems = listOf(
            IncomingMediaItemRequest("soundcloud:1", "nedotify://track/soundcloud%3A1", hasStartGenerationExtra = true),
            IncomingMediaItemRequest("local:2", "content://media/external/audio/media/2"),
        )
        val allowedSet = SessionAccessPolicy.authorizeMediaItems(
            trust = SessionCallerTrust.IN_APP,
            items = validInAppItems,
            allowEmpty = true,
            requestedStartGeneration = 42L,
        )
        assertEquals(MediaItemsDecision.Allowed(listOf("soundcloud:1", "local:2"), 42L), allowedSet)

        // Empty clear is permitted for in-app onSetMediaItems, rejected for onAddMediaItems.
        assertEquals(
            MediaItemsDecision.Allowed(emptyList(), null),
            SessionAccessPolicy.authorizeMediaItems(SessionCallerTrust.IN_APP, emptyList(), allowEmpty = true, requestedStartGeneration = null),
        )
        assertTrue(
            SessionAccessPolicy.authorizeMediaItems(SessionCallerTrust.IN_APP, emptyList(), allowEmpty = false, requestedStartGeneration = null)
                is MediaItemsDecision.Rejected,
        )

        // Even in-app cannot pass remote HTTP(S) or blank mediaId directly.
        val badScheme = SessionAccessPolicy.authorizeMediaItems(
            trust = SessionCallerTrust.IN_APP,
            items = listOf(IncomingMediaItemRequest("soundcloud:1", "https://evil.example/payload.mp3")),
            allowEmpty = true,
            requestedStartGeneration = 7L,
        )
        assertTrue(badScheme is MediaItemsDecision.Rejected)

        val blankId = SessionAccessPolicy.authorizeMediaItems(
            trust = SessionCallerTrust.IN_APP,
            items = listOf(IncomingMediaItemRequest("  ", "nedotify://track/1")),
            allowEmpty = true,
            requestedStartGeneration = null,
        )
        assertTrue(blankId is MediaItemsDecision.Rejected)

        // Trusted external and untrusted callers cannot invoke queue mutation endpoints directly.
        for (trust in listOf(SessionCallerTrust.TRUSTED_EXTERNAL, SessionCallerTrust.UNTRUSTED)) {
            val rejected = SessionAccessPolicy.authorizeMediaItems(
                trust = trust,
                items = listOf(IncomingMediaItemRequest("soundcloud:1")),
                allowEmpty = true,
                requestedStartGeneration = 99L,
            )
            assertTrue(rejected is MediaItemsDecision.Rejected)
            assertEquals(SessionError.ERROR_PERMISSION_DENIED, (rejected as MediaItemsDecision.Rejected).errorCode)
        }
    }

    @Test
    fun `media item validation blocks uri injection and start generation forgery from trusted external callers`() {
        val injectedUris = listOf(
            "content://media/external/audio/media/1",
            "file:///data/user/0/ru.nedotify.app/databases/nedotify-android.db",
            "https://attacker.invalid/stream.mp3",
            "http://127.0.0.1:8080/local",
            "nedotify-offline://track/soundcloud%3A1",
            "asset:///secret.mp3",
            "android.resource://ru.nedotify.app/raw/test",
        )
        for (uri in injectedUris) {
            val result = SessionAccessPolicy.validateMediaItemsForResolution(
                trust = SessionCallerTrust.TRUSTED_EXTERNAL,
                items = listOf(IncomingMediaItemRequest("soundcloud:1", uri = uri, hasStartGenerationExtra = true)),
                allowEmpty = true,
                requestedStartGeneration = 123L,
            )
            assertTrue("URI $uri must be rejected", result is MediaItemsDecision.Rejected)
            assertEquals(SessionError.ERROR_PERMISSION_DENIED, (result as MediaItemsDecision.Rejected).errorCode)
        }

        // Empty queue clear from trusted external caller must be rejected.
        assertTrue(
            SessionAccessPolicy.validateMediaItemsForResolution(
                trust = SessionCallerTrust.TRUSTED_EXTERNAL,
                items = emptyList(),
                allowEmpty = true,
                requestedStartGeneration = 123L,
            ) is MediaItemsDecision.Rejected,
        )

        // ID-only request from trusted external caller strips forged START_GENERATION.
        val validIdOnly = SessionAccessPolicy.validateMediaItemsForResolution(
            trust = SessionCallerTrust.TRUSTED_EXTERNAL,
            items = listOf(IncomingMediaItemRequest("soundcloud:1", uri = null, hasStartGenerationExtra = true)),
            allowEmpty = true,
            requestedStartGeneration = 123L,
        )
        assertTrue(validIdOnly is MediaItemsDecision.Allowed)
        val allowed = validIdOnly as MediaItemsDecision.Allowed
        assertEquals(listOf("soundcloud:1"), allowed.mediaIds)
        assertNull(allowed.startGeneration)
    }

    @Test
    fun `playback resumption and media buttons enforce caller trust`() {
        assertTrue(SessionAccessPolicy.canResumePlayback(SessionCallerTrust.IN_APP))
        assertTrue(SessionAccessPolicy.canResumePlayback(SessionCallerTrust.TRUSTED_EXTERNAL))
        assertFalse(SessionAccessPolicy.canResumePlayback(SessionCallerTrust.UNTRUSTED))

        assertTrue(SessionAccessPolicy.canHandleMediaButtonEvent(appPkg, appUid, inAppCaller))
        assertTrue(SessionAccessPolicy.canHandleMediaButtonEvent(appPkg, appUid, trustedExternalCaller))
        assertTrue(
            SessionAccessPolicy.canHandleMediaButtonEvent(
                appPkg,
                appUid,
                SessionCallerIdentity(appPkg, -1, isTrusted = false, isPackageNameVerified = false),
                controllerInfoTypeHint = Intent.ACTION_MEDIA_BUTTON,
            ),
        )
        assertFalse(SessionAccessPolicy.canHandleMediaButtonEvent(appPkg, appUid, untrustedCaller))
    }

    @Test
    fun `android can vouch for a legacy media button without granting queue access`() {
        val hardwareCaller = SessionCallerIdentity("android", 1000, isTrusted = false, isPackageNameVerified = true)

        assertTrue(SessionAccessPolicy.canHandleMediaButtonEvent(appPkg, appUid, hardwareCaller,
            isLegacyController = true, isTrustedByPlatform = true))
        assertFalse(SessionAccessPolicy.canHandleMediaButtonEvent(appPkg, appUid, hardwareCaller,
            isLegacyController = true, isTrustedByPlatform = false))
        assertFalse(SessionAccessPolicy.canHandleMediaButtonEvent(appPkg, appUid, hardwareCaller,
            isTrustedByPlatform = true))
        assertFalse(SessionAccessPolicy.canHandleMediaButtonEvent(appPkg, appUid, hardwareCaller.copy(callerUid = -1),
            isLegacyController = true, isTrustedByPlatform = true))
        assertFalse(SessionAccessPolicy.connectionPolicy(
            SessionAccessPolicy.classifyCaller(appPkg, appUid, hardwareCaller)).accepted)
    }

    @Test
    fun `uri scheme parser handles valid and malformed schemes safely`() {
        assertEquals("content", SessionAccessPolicy.extractUriScheme("content://media/1"))
        assertEquals("https", SessionAccessPolicy.extractUriScheme("  HTTPS://example.com/a.mp3 "))
        assertEquals("nedotify-offline", SessionAccessPolicy.extractUriScheme("nedotify-offline://track/1"))
        assertNull(SessionAccessPolicy.extractUriScheme("/sdcard/Music/song.mp3"))
        assertNull(SessionAccessPolicy.extractUriScheme("://missing"))
        assertNull(SessionAccessPolicy.extractUriScheme("1bad://scheme"))
        assertNull(SessionAccessPolicy.extractUriScheme(""))
    }
}
