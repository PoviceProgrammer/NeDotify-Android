package ru.nedotify.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.CacheCategory
import ru.nedotify.app.data.CacheCategoryStats
import ru.nedotify.app.data.CacheStorageSnapshot
import ru.nedotify.app.ui.style.UiStyle

class CacheStorageScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun rendersCacheAndStorageBreakdownLimitPickerAndSelectiveClear() {
        val snapshot = CacheStorageSnapshot(
            loading = false,
            audioCache = CacheCategoryStats(CacheCategory.AUDIO_CACHE, 1_258_291L, 15),
            artwork = CacheCategoryStats(CacheCategory.ARTWORK, 23_173_529L, 234),
            lyrics = CacheCategoryStats(CacheCategory.LYRICS, 136_908L, 16),
            other = CacheCategoryStats(CacheCategory.OTHER, 28_876L, 4),
            freeDeviceBytes = 48_533_130_444L,
        )
        val limitMb = mutableStateOf(2048)
        val wifiOnly = mutableStateOf(false)
        var cleared: Set<CacheCategory>? = null

        compose.setContent {
            NeDotifyTheme(false, accent = "mint", uiStyle = UiStyle.Branded) {
                CacheStorageContent(
                    snapshot = snapshot,
                    cacheLimitMb = limitMb.value,
                    wifiOnlyDownloads = wifiOnly.value,
                    downloadedCount = 2,
                    downloadedBytes = 6_920_601L,
                    onBack = {},
                    onCacheLimitChange = { limitMb.value = it },
                    onWifiOnlyChange = { wifiOnly.value = it },
                    onClearSelected = { cleared = it },
                )
            }
        }

        compose.onNodeWithText("Кэш и хранилище").assertIsDisplayed()
        compose.onNodeWithTag("cache-donut-card").assertIsDisplayed()
        compose.onNodeWithText("Содержимое кэша").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("15 треков").assertIsDisplayed()
        compose.onNodeWithText("234 обложки").assertIsDisplayed()
        compose.onNodeWithText("16 песен").assertIsDisplayed()

        // Uncheck lyrics so only 3 categories remain selected
        compose.onNodeWithTag("cache-category-lyrics").performScrollTo().performClick()

        // Change cache limit via Bottom Sheet
        compose.onNodeWithTag("cache-limit-row").performScrollTo().performClick()
        compose.onNodeWithText("512 МБ").performClick()
        compose.runOnIdle { assertEquals(512, limitMb.value) }

        // Toggle Wi-Fi only downloads
        compose.onNodeWithText("Скачивать только по Wi-Fi").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(true, wifiOnly.value) }

        // Clear selected categories
        compose.onNodeWithTag("cache-clear-button").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(
                setOf(CacheCategory.AUDIO_CACHE, CacheCategory.ARTWORK, CacheCategory.OTHER),
                cleared,
            )
        }
    }
}
