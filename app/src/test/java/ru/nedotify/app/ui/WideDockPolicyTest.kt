package ru.nedotify.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WideDockPolicyTest {
    @Test fun dockPlacementFromIdParsesValidAndFallsBackForInvalid() {
        assertEquals(DockPlacement.BOTTOM, DockPlacement.fromId("bottom"))
        assertEquals(DockPlacement.LEFT, DockPlacement.fromId("left"))
        assertEquals(DockPlacement.RIGHT, DockPlacement.fromId("right"))
        assertEquals(DockPlacement.BOTTOM, DockPlacement.fromId("unknown"))
        assertEquals(DockPlacement.BOTTOM, DockPlacement.fromId(""))
    }

    @Test fun knownWideFoldRegistryMatchesTargetModelsAndExcludesClassicNarrowAndCandybarPhones() {
        // Target wide-format foldables
        assertTrue(isKnownWideFoldDevice("samsung", "samsung", "Galaxy Z Fold 8", "q8q", "q8qxxx"))
        assertTrue(isKnownWideFoldDevice("samsung", "samsung", "SM-F976B", "", ""))
        assertTrue(isKnownWideFoldDevice("samsung", "samsung", "Galaxy Z Fold 9", "q9q", "q9qxxx"))
        assertTrue(isKnownWideFoldDevice("samsung", "samsung", "SM-F986B", "", ""))
        assertTrue(isKnownWideFoldDevice("Xiaomi", "Xiaomi", "Xiaomi Fold 18", "", ""))
        assertTrue(isKnownWideFoldDevice("Xiaomi", "Xiaomi", "Xiaomi MIX Fold 18", "", ""))
        assertTrue(isKnownWideFoldDevice("HUAWEI", "HUAWEI", "HUAWEI Pura X", "", ""))
        assertTrue(isKnownWideFoldDevice("HUAWEI", "HUAWEI", "VDE-AL00", "", ""))
        assertTrue(isKnownWideFoldDevice("HUAWEI", "HUAWEI", "HUAWEI Pura X Max", "", ""))
        assertTrue(isKnownWideFoldDevice("HUAWEI", "HUAWEI", "Mate XT", "", ""))
        assertTrue(isKnownWideFoldDevice("Google", "google", "Pixel Fold", "felix", "felix"))
        assertTrue(isKnownWideFoldDevice("Google", "google", "Pixel 9 Pro Fold", "comet", "comet"))
        assertTrue(isKnownWideFoldDevice("OPPO", "OPPO", "Find N3", "", ""))
        assertTrue(isKnownWideFoldDevice("OnePlus", "OnePlus", "OnePlus Open", "", ""))
        assertTrue(isKnownWideFoldDevice("HONOR", "HONOR", "Magic V3", "", ""))
        assertTrue(isKnownWideFoldDevice("vivo", "vivo", "X Fold3", "", ""))

        // Classic narrow foldables and standard candybar phones must NOT match
        assertFalse(isKnownWideFoldDevice("samsung", "samsung", "SM-F956B", "q6q", "q6qxxx"))
        assertFalse(isKnownWideFoldDevice("samsung", "samsung", "Galaxy Z Fold 6", "", ""))
        assertFalse(isKnownWideFoldDevice("samsung", "samsung", "Galaxy Z Fold 7", "", ""))
        assertFalse(isKnownWideFoldDevice("samsung", "samsung", "Galaxy S25", "pa1q", "pa1qxxx"))
        assertFalse(isKnownWideFoldDevice("Google", "google", "Pixel 9", "tokay", "tokay"))
    }

    @Test fun standardPhoneHidesSettingAndKeepsBottomDockInBothOrientations() {
        val portrait = DeviceScreenCapabilities(windowWidthDp = 412, windowHeightDp = 915, smallestScreenWidthDp = 412, maxDisplayWidthDp = 412, maxDisplayHeightDp = 915)
        val landscape = DeviceScreenCapabilities(windowWidthDp = 915, windowHeightDp = 412, smallestScreenWidthDp = 412, maxDisplayWidthDp = 412, maxDisplayHeightDp = 915)
        assertFalse(shouldShowDockSetting(portrait))
        assertFalse(shouldShowInnerScreenDockSetting(portrait))
        assertFalse(isWideScreenForDock(portrait))
        assertEquals(DisplayScreenRole.SINGLE, currentDisplayScreenRole(portrait))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.RIGHT, portrait))
        assertFalse(shouldShowDockSetting(landscape))
        assertFalse(isWideScreenForDock(landscape))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.LEFT, landscape))
    }

    @Test fun zFold8OuterScreenAppliesDockEvenWhenInnerScreenToggleIsOff() {
        val modelMatchedOuter = DeviceScreenCapabilities(
            windowWidthDp = 412,
            windowHeightDp = 820,
            smallestScreenWidthDp = 412,
            maxDisplayWidthDp = 412,
            maxDisplayHeightDp = 820,
            hasHingeSensor = true,
            isFoldableModel = true,
            isWideFoldDevice = true,
            hingeAngleDeg = 0f,
        )
        assertEquals(DisplayScreenRole.OUTER, currentDisplayScreenRole(modelMatchedOuter))
        assertTrue(shouldShowDockSetting(modelMatchedOuter))
        assertTrue(shouldShowInnerScreenDockSetting(modelMatchedOuter))
        assertTrue(isWideScreenForDock(modelMatchedOuter))
        assertEquals(DockPlacement.RIGHT, effectiveDockPlacement(DockPlacement.RIGHT, modelMatchedOuter, dockOnInnerScreen = true))
        assertEquals(DockPlacement.RIGHT, effectiveDockPlacement(DockPlacement.RIGHT, modelMatchedOuter, dockOnInnerScreen = false))

        // Generic wide outer display geometry (no model match)
        val geometryOuter = DeviceScreenCapabilities(
            windowWidthDp = 440,
            windowHeightDp = 760,
            smallestScreenWidthDp = 440,
            maxDisplayWidthDp = 440,
            maxDisplayHeightDp = 760,
            hasHingeSensor = true,
            hingeAngleDeg = 0f,
        )
        assertEquals(DisplayScreenRole.OUTER, currentDisplayScreenRole(geometryOuter))
        assertTrue(isWideScreenForDock(geometryOuter))
        assertEquals(DockPlacement.LEFT, effectiveDockPlacement(DockPlacement.LEFT, geometryOuter, dockOnInnerScreen = false))
    }

    @Test fun wideFoldInnerScreenRespectsInnerScreenToggle() {
        val inner = DeviceScreenCapabilities(
            windowWidthDp = 740,
            windowHeightDp = 860,
            smallestScreenWidthDp = 740,
            maxDisplayWidthDp = 740,
            maxDisplayHeightDp = 860,
            hasHingeSensor = true,
            isFoldableModel = true,
            isWideFoldDevice = true,
            hingeAngleDeg = 180f,
        )
        assertEquals(DisplayScreenRole.INNER, currentDisplayScreenRole(inner))
        assertTrue(shouldShowDockSetting(inner))
        assertTrue(shouldShowInnerScreenDockSetting(inner))
        assertEquals(DockPlacement.RIGHT, effectiveDockPlacement(DockPlacement.RIGHT, inner, dockOnInnerScreen = true))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.RIGHT, inner, dockOnInnerScreen = false))
    }

    @Test fun huaweiPuraXTinyOuterStaysBottomAndUnfoldedInnerRespectsToggle() {
        val outer = DeviceScreenCapabilities(
            windowWidthDp = 360,
            windowHeightDp = 360,
            smallestScreenWidthDp = 360,
            maxDisplayWidthDp = 360,
            maxDisplayHeightDp = 360,
            hasHingeSensor = true,
            isFoldableModel = true,
            isWideFoldDevice = true,
            hingeAngleDeg = 0f,
        )
        assertEquals(DisplayScreenRole.OUTER, currentDisplayScreenRole(outer))
        assertFalse(isWideScreenForDock(outer))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.RIGHT, outer, dockOnInnerScreen = true))

        val inner = DeviceScreenCapabilities(
            windowWidthDp = 500,
            windowHeightDp = 800,
            smallestScreenWidthDp = 500,
            maxDisplayWidthDp = 500,
            maxDisplayHeightDp = 800,
            hasHingeSensor = true,
            isFoldableModel = true,
            isWideFoldDevice = true,
            hingeAngleDeg = 180f,
        )
        assertEquals(DisplayScreenRole.INNER, currentDisplayScreenRole(inner))
        assertTrue(isWideScreenForDock(inner))
        assertEquals(DockPlacement.LEFT, effectiveDockPlacement(DockPlacement.LEFT, inner, dockOnInnerScreen = true))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.LEFT, inner, dockOnInnerScreen = false))
    }

    @Test fun classicNarrowFoldOuterStaysBottomAndInnerRespectsToggle() {
        val outer = DeviceScreenCapabilities(
            windowWidthDp = 374,
            windowHeightDp = 882,
            smallestScreenWidthDp = 374,
            maxDisplayWidthDp = 374,
            maxDisplayHeightDp = 882,
            hasHingeSensor = true,
            isFoldableModel = true,
            hingeAngleDeg = 0f,
        )
        assertEquals(DisplayScreenRole.OUTER, currentDisplayScreenRole(outer))
        assertTrue(shouldShowDockSetting(outer))
        assertTrue(shouldShowInnerScreenDockSetting(outer))
        assertFalse(isWideScreenForDock(outer))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.RIGHT, outer))

        val inner = DeviceScreenCapabilities(
            windowWidthDp = 720,
            windowHeightDp = 840,
            smallestScreenWidthDp = 720,
            hasHingeSensor = true,
            isFoldableModel = true,
            hingeAngleDeg = 180f,
        )
        assertEquals(DisplayScreenRole.INNER, currentDisplayScreenRole(inner))
        assertEquals(DockPlacement.LEFT, effectiveDockPlacement(DockPlacement.LEFT, inner, dockOnInnerScreen = true))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.LEFT, inner, dockOnInnerScreen = false))
    }

    @Test fun unfoldedNarrowSplitScreenStaysBottom() {
        val split = DeviceScreenCapabilities(
            windowWidthDp = 370,
            windowHeightDp = 860,
            smallestScreenWidthDp = 740,
            maxDisplayWidthDp = 740,
            maxDisplayHeightDp = 860,
            hasHingeSensor = true,
            isFoldableModel = true,
            isWideFoldDevice = true,
            hingeAngleDeg = 180f,
        )
        assertEquals(DisplayScreenRole.INNER, currentDisplayScreenRole(split))
        assertFalse(isWideScreenForDock(split))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.RIGHT, split, dockOnInnerScreen = true))
    }

    @Test fun multiDisplayDeviceShowsSettingAndOnlyAppliesWhenWindowIsWide() {
        val narrow = DeviceScreenCapabilities(windowWidthDp = 412, windowHeightDp = 915, hasMultipleDisplays = true)
        val wide = DeviceScreenCapabilities(windowWidthDp = 800, windowHeightDp = 900, hasMultipleDisplays = true)
        assertTrue(shouldShowDockSetting(narrow))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.LEFT, narrow))
        assertTrue(shouldShowDockSetting(wide))
        assertEquals(DockPlacement.LEFT, effectiveDockPlacement(DockPlacement.LEFT, wide))
    }

    @Test fun persistedCornerPlacementAndInnerToggleKeepSettingVisible() {
        val narrow = DeviceScreenCapabilities(windowWidthDp = 412, windowHeightDp = 915, smallestScreenWidthDp = 412)
        assertTrue(shouldShowDockSetting(narrow, DockPlacement.LEFT))
        assertTrue(shouldShowDockSetting(narrow, DockPlacement.RIGHT))
        assertTrue(shouldShowDockSetting(narrow, DockPlacement.BOTTOM, dockOnInnerScreen = false))
        assertTrue(shouldShowInnerScreenDockSetting(narrow, dockOnInnerScreen = false))
        assertEquals(DockPlacement.BOTTOM, effectiveDockPlacement(DockPlacement.RIGHT, narrow))
    }
}
