package ru.nedotify.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginIslandExperimentalAdapterTest {

    private class FakeTransport(
        var throwOnNotify: Throwable? = null,
    ) : OriginIslandTransport {
        val posted = mutableListOf<OriginIslandPayloadSpec>()
        val cancelledIds = mutableListOf<Int>()

        override fun notifySuperX(spec: OriginIslandPayloadSpec) {
            throwOnNotify?.let { throw it }
            posted += spec
        }

        override fun cancel(notificationId: Int) {
            cancelledIds += notificationId
        }
    }

    private fun originOs6Env() = DeviceEnvironment(
        manufacturer = "vivo",
        brand = "vivo",
        model = "V2502A",
        sdkInt = 36,
        vivoOsName = "OriginOS",
        vivoOsVersion = "6.0",
        vivoDisplayId = "OriginOS 6",
        vivoOverseas = "0",
    )

    private fun originOs7Env() = DeviceEnvironment(
        manufacturer = "vivo",
        brand = "vivo",
        model = "V2502DA",
        sdkInt = 37,
        vivoOsName = "Funtouch",
        vivoOsVersion = "17.0",
        vivoDisplayId = "OriginOS 7",
        vivoOverseas = "no",
    )

    private val trackOne = OriginIslandTrackSnapshot("t1", "Midnight City", "M83", "Hurry Up")
    private val trackTwo = OriginIslandTrackSnapshot("t2", "Resonance", "HOME", "Odyssey")

    @Test
    fun `detects Vivo X300 Pro OriginOS 6 as whitelist-restricted with experimental superx capability`() {
        val caps = OemIslandCompatibility.detect(originOs6Env())
        assertEquals(OemIslandFamily.VIVO_ORIGIN_OS, caps.family)
        assertEquals(6, caps.osMajorVersion)
        assertEquals(NativeMediaIslandSupport.OEM_WHITELIST_RESTRICTED, caps.mediaIslandSupport)
        assertTrue(caps.requiresPackageWhitelistForNativeMedia)
        assertTrue(caps.supportsExperimentalSuperX)
        assertTrue(caps.supportsStandardMediaStyle)
    }

    @Test
    fun `detects OriginOS 7 on the X300 Pro satellite edition despite the legacy Funtouch property`() {
        val caps = OemIslandCompatibility.detect(originOs7Env())
        assertEquals(OemIslandFamily.VIVO_ORIGIN_OS, caps.family)
        assertEquals("OriginOS 7", caps.osLabel)
        assertEquals(7, caps.osMajorVersion)
        assertEquals(NativeMediaIslandSupport.OEM_WHITELIST_RESTRICTED, caps.mediaIslandSupport)
        assertTrue(caps.requiresPackageWhitelistForNativeMedia)
        assertTrue(caps.supportsExperimentalSuperX)
    }

    @Test
    fun `keeps a Funtouch build with a matching display ID classified as Funtouch`() {
        val caps = OemIslandCompatibility.detect(originOs7Env().copy(vivoDisplayId = "Funtouch OS 17"))
        assertEquals(OemIslandFamily.VIVO_FUNTOUCH_OS, caps.family)
        assertFalse(caps.supportsExperimentalSuperX)
    }

    @Test
    fun `detects Xiaomi HyperOS, OPPO ColorOS, Samsung One UI, and Android 16 AOSP correctly`() {
        val xiaomi = OemIslandCompatibility.detect(
            DeviceEnvironment("Xiaomi", "Redmi", "24129PN74C", 35, hyperOsVersionName = "OS2.0.10.0"),
        )
        assertEquals(OemIslandFamily.XIAOMI_HYPER_OS, xiaomi.family)
        assertEquals(2, xiaomi.osMajorVersion)
        assertEquals(NativeMediaIslandSupport.SUPPORTED_VIA_MEDIA_STYLE, xiaomi.mediaIslandSupport)
        assertFalse(xiaomi.supportsExperimentalSuperX)

        val oplus = OemIslandCompatibility.detect(
            DeviceEnvironment("OnePlus", "OnePlus", "PJZ110", 35, oplusRomVersion = "V15.0.0"),
        )
        assertEquals(OemIslandFamily.OPPO_COLOR_OS, oplus.family)
        assertEquals(15, oplus.osMajorVersion)
        assertEquals(NativeMediaIslandSupport.OEM_WHITELIST_RESTRICTED, oplus.mediaIslandSupport)
        assertFalse(oplus.supportsExperimentalSuperX)

        val samsung = OemIslandCompatibility.detect(
            DeviceEnvironment("samsung", "samsung", "SM-S938B", 35, oneUiVersion = "70000"),
        )
        assertEquals(OemIslandFamily.SAMSUNG_ONE_UI, samsung.family)
        assertEquals(7, samsung.osMajorVersion)
        assertEquals(NativeMediaIslandSupport.SUPPORTED_VIA_MEDIA_STYLE, samsung.mediaIslandSupport)
        assertFalse(samsung.supportsExperimentalSuperX)

        val aosp16 = OemIslandCompatibility.detect(
            DeviceEnvironment("Google", "google", "Pixel 9", 36),
        )
        assertEquals(OemIslandFamily.AOSP_LIVE_UPDATES, aosp16.family)
        assertEquals(NativeMediaIslandSupport.STANDARD_MEDIA_STYLE, aosp16.mediaIslandSupport)
        assertFalse(aosp16.supportsExperimentalSuperX)
    }

    @Test
    fun `adapter is disabled by default and produces zero side effects on OriginOS`() {
        val transport = FakeTransport()
        val adapter = OriginIslandExperimentalAdapter(
            capabilities = OemIslandCompatibility.detect(originOs6Env()),
            hasNotificationPermission = { true },
            transport = transport,
        )

        assertFalse(OriginIslandExperimentalAdapter.DEFAULT_ENABLED)
        assertFalse(adapter.enabled)
        assertFalse(adapter.canActivate())

        adapter.onPlaybackChanged(trackOne, isPlaying = true)
        adapter.onPlaybackChanged(trackTwo, isPlaying = true)
        adapter.onPlaybackChanged(trackTwo, isPlaying = false)
        adapter.onPlaybackError()
        adapter.release()

        assertFalse(adapter.isActive)
        assertTrue(transport.posted.isEmpty())
        assertTrue(transport.cancelledIds.isEmpty())
    }

    @Test
    fun `adapter never activates on non-Vivo OEM or without POST_NOTIFICATIONS permission`() {
        val xiaomiTransport = FakeTransport()
        val xiaomiAdapter = OriginIslandExperimentalAdapter(
            capabilities = OemIslandCompatibility.detect(
                DeviceEnvironment("Xiaomi", "Xiaomi", "24129PN74C", 35, hyperOsVersionName = "OS2.0"),
            ),
            hasNotificationPermission = { true },
            transport = xiaomiTransport,
            initialEnabled = true,
        )
        assertFalse(xiaomiAdapter.canActivate())
        xiaomiAdapter.onPlaybackChanged(trackOne, isPlaying = true)
        assertTrue(xiaomiTransport.posted.isEmpty())

        val deniedTransport = FakeTransport()
        val deniedAdapter = OriginIslandExperimentalAdapter(
            capabilities = OemIslandCompatibility.detect(originOs6Env()),
            hasNotificationPermission = { false },
            transport = deniedTransport,
            initialEnabled = true,
        )
        assertFalse(deniedAdapter.canActivate())
        deniedAdapter.onPlaybackChanged(trackOne, isPlaying = true)
        assertTrue(deniedTransport.posted.isEmpty())
    }

    @Test
    fun `lifecycle emits CREATE, deduplicates identical state, emits UPDATE on track change, and END plus cancel on pause and release`() {
        val transport = FakeTransport()
        val adapter = OriginIslandExperimentalAdapter(
            capabilities = OemIslandCompatibility.detect(originOs6Env()),
            hasNotificationPermission = { true },
            transport = transport,
            initialEnabled = true,
        )

        assertNotEquals(
            OriginIslandExperimentalAdapter.MEDIA3_DEFAULT_NOTIFICATION_ID,
            OriginIslandExperimentalAdapter.EXPERIMENTAL_NOTIFICATION_ID,
        )

        adapter.onPlaybackChanged(trackOne, isPlaying = true)
        adapter.onPlaybackChanged(trackOne, isPlaying = true) // duplicate ignored
        adapter.onPlaybackChanged(trackTwo, isPlaying = true)
        adapter.onPlaybackChanged(trackTwo, isPlaying = false)

        assertEquals(3, transport.posted.size)
        assertEquals(OriginIslandOperation.CREATE, transport.posted[0].operation)
        assertEquals("Midnight City", transport.posted[0].title)
        assertEquals("M83", transport.posted[0].content)
        assertEquals(OriginIslandExperimentalAdapter.EXPERIMENTAL_NOTIFICATION_ID, transport.posted[0].notificationId)
        assertFalse(transport.posted[0].showNotify)

        assertEquals(OriginIslandOperation.UPDATE, transport.posted[1].operation)
        assertEquals("Resonance", transport.posted[1].title)

        assertEquals(OriginIslandOperation.END, transport.posted[2].operation)
        assertEquals(listOf(OriginIslandExperimentalAdapter.EXPERIMENTAL_NOTIFICATION_ID), transport.cancelledIds)
        assertFalse(adapter.isActive)

        // Re-activate then release cleanly
        adapter.onPlaybackChanged(trackOne, isPlaying = true)
        assertTrue(adapter.isActive)
        adapter.release()
        assertFalse(adapter.isActive)
        assertEquals(OriginIslandOperation.END, transport.posted.last().operation)
        assertEquals(2, transport.cancelledIds.size)
    }

    @Test
    fun `disabling adapter mid-playback cleanly ends and cancels auxiliary notification`() {
        val transport = FakeTransport()
        val adapter = OriginIslandExperimentalAdapter(
            capabilities = OemIslandCompatibility.detect(originOs6Env()),
            hasNotificationPermission = { true },
            transport = transport,
            initialEnabled = true,
        )

        adapter.onPlaybackChanged(trackOne, isPlaying = true)
        assertTrue(adapter.isActive)

        adapter.setEnabled(false)
        assertFalse(adapter.enabled)
        assertFalse(adapter.isActive)
        assertEquals(OriginIslandOperation.END, transport.posted.last().operation)
        assertEquals(listOf(OriginIslandExperimentalAdapter.EXPERIMENTAL_NOTIFICATION_ID), transport.cancelledIds)
    }

    @Test
    fun `transport failure is swallowed, cancels auxiliary notification, and never crashes playback`() {
        val transport = FakeTransport(throwOnNotify = SecurityException("OEM blocked superx"))
        val adapter = OriginIslandExperimentalAdapter(
            capabilities = OemIslandCompatibility.detect(originOs6Env()),
            hasNotificationPermission = { true },
            transport = transport,
            initialEnabled = true,
        )

        adapter.onPlaybackChanged(trackOne, isPlaying = true)

        assertFalse(adapter.isActive)
        assertEquals("OEM blocked superx", adapter.lastError)
        assertEquals(listOf(OriginIslandExperimentalAdapter.EXPERIMENTAL_NOTIFICATION_ID), transport.cancelledIds)

        // Recovery once transport succeeds again
        transport.throwOnNotify = null
        adapter.onPlaybackChanged(trackTwo, isPlaying = true)
        assertTrue(adapter.isActive)
        assertNull(adapter.lastError)
        assertEquals(OriginIslandOperation.CREATE, transport.posted.single().operation)
    }
}
