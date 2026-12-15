package ru.nedotify.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LyricsTranslationTest {
    @get:Rule val temp = TemporaryFolder()

    private fun googleResponse(translated: String, detected: String = "en"): MockResponse {
        val segments = JSONArray().put(JSONArray().put(translated).put("orig"))
        val root = JSONArray().put(segments).put(JSONArray()).put(detected)
        return MockResponse().setHeader("Content-Type", "application/json").setBody(root.toString())
    }

    @Test fun settingsDefaultToEnglishToRussianWithAutoDetectAndRoundTrip() {
        val defaults = LyricsTranslationSettings()
        assertEquals(LyricsLanguage.EN, defaults.sourceLanguage)
        assertEquals(LyricsLanguage.RU, defaults.targetLanguage)
        assertTrue(defaults.autoDetectSource)
        assertEquals(defaults, LyricsTranslationSettings.decode(defaults.encode()))
        assertEquals(defaults, LyricsTranslationSettings.decode(null))
        assertEquals(defaults, LyricsTranslationSettings.decode("bad|data"))

        val custom = LyricsTranslationSettings(LyricsLanguage.DE, LyricsLanguage.FR, autoDetectSource = false)
        assertEquals(custom, LyricsTranslationSettings.decode(custom.encode()))
    }

    @Test fun languageDetectorIdentifiesCommonScriptsAndLanguages() {
        assertEquals(LyricsLanguage.RU, LyricsLanguageDetector.detect("Ночь гасит окна и сердце бьётся тише\nМы ждём рассвета"))
        assertEquals(LyricsLanguage.UK, LyricsLanguageDetector.detect("Тільки ти і ніч, це серце не спить\nКоли ти поруч"))
        assertEquals(LyricsLanguage.EN, LyricsLanguageDetector.detect("We never know what the night will bring\nJust hold my heart and sing"))
        assertEquals(LyricsLanguage.DE, LyricsLanguageDetector.detect("Ich weiß nicht mehr wo wir sind\nFür dich und mein Herz"))
        assertEquals(LyricsLanguage.ES, LyricsLanguageDetector.detect("Quiero vivir esta noche sin miedo\nSiempre en mi corazón"))
        assertEquals(LyricsLanguage.JA, LyricsLanguageDetector.detect("夜の空に星が光る\nきみの声が聞こえる"))
        assertEquals(LyricsLanguage.KO, LyricsLanguageDetector.detect("어두운 밤하늘 별빛 아래\n너의 이름을 불러"))
    }

    @Test fun skipsNetworkWhenDetectedLanguageMatchesTargetLanguage() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val translator = LyricsTranslator(MusicNetwork(), endpoint = server.url("/translate").toString())
            val lines = listOf(
                LrcLine(1000L, "Ночь гасит окна в тихом городе"),
                LrcLine(4000L, "И мы снова ждём рассвета"),
            )
            val result = translator.translate("", lines, LyricsTranslationSettings(LyricsLanguage.EN, LyricsLanguage.RU, autoDetectSource = true))
            assertTrue(result.alreadyInTarget)
            assertEquals(LyricsLanguage.RU, result.detectedSource)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun translatesSyncedLyricsWithContextPreservingLineAlignmentAndDiskCache() = runBlocking {
        val folder = temp.newFolder()
        val lines = listOf(
            LrcLine(1_000L, "Hello darkness my old friend"),
            LrcLine(3_500L, ""),
            LrcLine(5_000L, "I've come to talk with you again"),
        )
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val tl = request.requestUrl?.queryParameter("tl")
                    return when (tl) {
                        "ru" -> googleResponse("⟪0⟫ Привет, тьма, мой старый друг ⟪1⟫ Я пришёл поговорить с тобой снова", "en")
                        "de" -> googleResponse("⟪0⟫ Hallo Dunkelheit mein alter Freund\n⟪1⟫ Ich bin gekommen um wieder mit dir zu reden", "en")
                        else -> MockResponse().setResponseCode(500)
                    }
                }
            }
            server.start()
            val endpoint = server.url("/translate").toString()
            val settingsRu = LyricsTranslationSettings(LyricsLanguage.EN, LyricsLanguage.RU, autoDetectSource = true)
            val translator1 = LyricsTranslator(MusicNetwork(), LyricsTranslationCache(folder), endpoint = endpoint)

            // Concurrent calls deduplicate to a single HTTP request.
            val (first, second) = awaitAll(
                async { translator1.translate("", lines, settingsRu) },
                async { translator1.translate("", lines, settingsRu) },
            )
            assertFalse(first.alreadyInTarget)
            assertEquals(listOf("Привет, тьма, мой старый друг", "", "Я пришёл поговорить с тобой снова"), first.lines)
            assertEquals(first, second)
            assertEquals(1, server.requestCount)

            // Persisted disk cache survives a new translator/cache instance without extra requests.
            val translator2 = LyricsTranslator(MusicNetwork(), LyricsTranslationCache(folder), endpoint = endpoint)
            val fromDisk = translator2.translate("", lines, settingsRu)
            assertEquals(first.lines, fromDisk.lines)
            assertEquals(1, server.requestCount)

            // Switching target language requests a separate translation and caches it independently.
            val settingsDe = settingsRu.copy(targetLanguage = LyricsLanguage.DE, autoDetectSource = false)
            val german = translator2.translate("", lines, settingsDe)
            assertEquals("Hallo Dunkelheit mein alter Freund", german.lines[0])
            assertEquals("", german.lines[1])
            assertEquals(2, server.requestCount)
            val recorded = List(2) { server.takeRequest() }
            assertEquals("auto", recorded[0].requestUrl?.queryParameter("sl"))
            assertEquals("ru", recorded[0].requestUrl?.queryParameter("tl"))
            assertEquals("en", recorded[1].requestUrl?.queryParameter("sl"))
            assertEquals("de", recorded[1].requestUrl?.queryParameter("tl"))

            // Replacing the original lyrics changes the fingerprint and invalidates the old cache entry.
            val replaced = listOf(LrcLine(1_000L, "Different song lyrics altogether"))
            assertNull(translator2.cached("", replaced, settingsRu))
        }
    }

    @Test fun alignsFallbackByNewlinesWhenProviderStripsMarkers() {
        val aligned = LyricsTranslator.alignChunkTranslation("Первая строка\nВторая строка\nТретья строка", 3)
        assertEquals(listOf("Первая строка", "Вторая строка", "Третья строка"), aligned)
    }

    @Test fun cachesAlreadyInTargetVerdictFromProviderToAvoidRepeatRequests() = runBlocking {
        val folder = temp.newFolder()
        val lines = listOf(LrcLine(1_000L, "Mmm ah yeah"), LrcLine(3_000L, "La la la"))
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    googleResponse("⟪0⟫ Ммм а да ⟪1⟫ Ла ла ла", detected = "ru")
            }
            server.start()
            val settings = LyricsTranslationSettings(LyricsLanguage.EN, LyricsLanguage.RU, autoDetectSource = true)
            val translator = LyricsTranslator(MusicNetwork(), LyricsTranslationCache(folder), endpoint = server.url("/translate").toString())

            val first = translator.translate("", lines, settings)
            assertTrue(first.alreadyInTarget)
            assertEquals(1, server.requestCount)

            val translatorRestarted = LyricsTranslator(MusicNetwork(), LyricsTranslationCache(folder), endpoint = server.url("/translate").toString())
            val cached = translatorRestarted.cached("", lines, settings)
            assertNotNull(cached)
            assertTrue(cached!!.alreadyInTarget)
            val second = translatorRestarted.translate("", lines, settings)
            assertTrue(second.alreadyInTarget)
            assertEquals("Cached alreadyInTarget result must not hit network again", 1, server.requestCount)
        }
    }
}
