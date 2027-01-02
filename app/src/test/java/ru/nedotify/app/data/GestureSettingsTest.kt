package ru.nedotify.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureSettingsTest {
    @Test fun defaultsMatchAllFiveSectionsAndTenSlots() {
        val defaults = GestureSettings()
        assertEquals(
            listOf("Библиотека", "Очередь", "Мини-плеер", "Полноэкранный плеер", "Тапы по обложке"),
            GestureSurface.entries.map(GestureSurface::label),
        )
        assertEquals(GestureAction.ENQUEUE, defaults[GestureSlot.LIBRARY_LEFT])
        assertEquals(GestureAction.FAVORITE, defaults[GestureSlot.LIBRARY_RIGHT])
        assertEquals(GestureAction.REMOVE, defaults[GestureSlot.QUEUE_LEFT])
        assertEquals(GestureAction.PREVIOUS, defaults[GestureSlot.QUEUE_RIGHT])
        assertEquals(GestureAction.NEXT, defaults[GestureSlot.MINI_LEFT])
        assertEquals(GestureAction.PREVIOUS, defaults[GestureSlot.MINI_RIGHT])
        assertEquals(GestureAction.NEXT, defaults[GestureSlot.FULL_LEFT])
        assertEquals(GestureAction.PREVIOUS, defaults[GestureSlot.FULL_RIGHT])
        assertEquals(GestureAction.FAVORITE, defaults[GestureSlot.DOUBLE_TAP])
        assertEquals(GestureAction.NEXT, defaults[GestureSlot.TRIPLE_TAP])
        assertEquals("", defaults.encode())
    }

    @Test fun eachSurfaceExposesOnlyContextValidActionsPlusOff() {
        assertEquals(
            listOf(GestureAction.ENQUEUE, GestureAction.PLAY_NEXT, GestureAction.FAVORITE, GestureAction.OFF),
            GestureSlot.LIBRARY_LEFT.options,
        )
        assertEquals(
            listOf(
                GestureAction.REMOVE,
                GestureAction.NEXT,
                GestureAction.PREVIOUS,
                GestureAction.FAVORITE,
                GestureAction.TOGGLE,
                GestureAction.OFF,
            ),
            GestureSlot.QUEUE_LEFT.options,
        )
        val playerOptions = listOf(
            GestureAction.NEXT,
            GestureAction.PREVIOUS,
            GestureAction.FAVORITE,
            GestureAction.TOGGLE,
            GestureAction.OFF,
        )
        for (slot in listOf(
            GestureSlot.MINI_LEFT,
            GestureSlot.MINI_RIGHT,
            GestureSlot.FULL_LEFT,
            GestureSlot.FULL_RIGHT,
            GestureSlot.DOUBLE_TAP,
            GestureSlot.TRIPLE_TAP,
        )) {
            assertEquals("Options for $slot", playerOptions, slot.options)
            assertFalse(GestureAction.REMOVE in slot.options)
            assertFalse(GestureAction.ENQUEUE in slot.options)
            assertFalse(GestureAction.PLAY_NEXT in slot.options)
        }
    }

    @Test fun everyValidReassignmentRoundTripsAndInvalidOnesAreRejected() {
        for (slot in GestureSlot.entries) {
            for (action in GestureAction.entries) {
                val updated = GestureSettings().withAction(slot, action)
                if (action in slot.options) {
                    assertEquals("Slot $slot should accept $action", action, updated[slot])
                    val decoded = GestureSettings.decode(updated.encode())
                    assertEquals("Round-trip for $slot -> $action", updated, decoded)
                    if (action == slot.default) {
                        assertEquals("Default assignment omits override", "", updated.encode())
                    } else {
                        assertTrue("Override encoded for $slot=$action", updated.encode().contains("${slot.name}=${action.name}"))
                    }
                } else {
                    assertEquals("Slot $slot must reject $action", GestureSettings(), updated)
                    assertEquals("Decode must reject $slot=$action", GestureSettings(), GestureSettings.decode("${slot.name}=${action.name}"))
                }
            }
        }
    }

    @Test fun resettingSlotBackToDefaultRestoresEqualityWithDefaultSettings() {
        val modified = GestureSlot.entries.fold(GestureSettings()) { acc, slot ->
            acc.withAction(slot, GestureAction.OFF)
        }
        assertEquals(GestureSlot.entries.size, modified.encode().split('|').size)
        assertEquals(modified, GestureSettings.decode(modified.encode()))

        val restored = GestureSlot.entries.fold(modified) { acc, slot ->
            acc.withAction(slot, slot.default)
        }
        assertEquals(GestureSettings(), restored)
        assertEquals("", restored.encode())
    }

    @Test fun decodeIgnoresNullBlankAndMalformedEntriesWhileKeepingValidOnes() {
        assertEquals(GestureSettings(), GestureSettings.decode(null))
        assertEquals(GestureSettings(), GestureSettings.decode(""))
        assertEquals(GestureSettings(), GestureSettings.decode("|||"))
        val decoded = GestureSettings.decode("NO_EQUALS|LIBRARY_LEFT=PLAY_NEXT|MINI_LEFT=REMOVE|TRIPLE_TAP=TOGGLE|BAD=OFF")
        assertEquals(GestureAction.PLAY_NEXT, decoded[GestureSlot.LIBRARY_LEFT])
        assertEquals(GestureAction.NEXT, decoded[GestureSlot.MINI_LEFT])
        assertEquals(GestureAction.TOGGLE, decoded[GestureSlot.TRIPLE_TAP])
    }
}
