package ru.nedotify.app.data

import org.junit.Assert.*
import org.junit.Test

class PlaylistTextAndFileParserTest {
    @Test fun parsesM3uHeadersNumberedLinesAndVkMultilineCopyPaste() {
        val raw = """
            #EXTM3U
            #PLAYLIST:Избранное VK
            #EXTINF:175,Miyagi & Andy Panda - Minor
            C:\Users\User\Music\minor.mp3
            1. Scriptonite — Положение 4:53
            2) Баста - Сансара
            Комета
            JONY
            2:42
        """.trimIndent()

        val preview = PlaylistTextAndFileParser.parse(raw)
        assertEquals("Избранное VK", preview.title)
        assertEquals(4, preview.tracks.size)
        assertEquals("Minor", preview.tracks[0].title)
        assertEquals(175_000L, preview.tracks[0].durationMs)
        assertEquals("Положение", preview.tracks[1].title)
        assertEquals(293_000L, preview.tracks[1].durationMs)
        assertEquals("Сансара", preview.tracks[2].title)
        assertEquals("Комета", preview.tracks[3].title)
        assertEquals("JONY", preview.tracks[3].artist)
        assertEquals(162_000L, preview.tracks[3].durationMs)
    }

    @Test fun customTitleOverridesHeaderAndCapsAtMaxItems() {
        val lines = (1..(CatalogImportController.MAX_ITEMS + 20)).joinToString("\n") { i ->
            "Artist $i — Track $i"
        }
        val preview = PlaylistTextAndFileParser.parse("#PLAYLIST:Ignored\n$lines", customTitle = "Мой импорт")
        assertEquals("Мой импорт", preview.title)
        assertEquals(CatalogImportController.MAX_ITEMS, preview.tracks.size)
        assertTrue(preview.warning.orEmpty().contains("500"))
    }

    @Test fun parsesExtInfWithAttributes() {
        val raw = """
            #EXTM3U
            #EXTINF:180 tvg-id="42" group-title="Rock",Linkin Park - Numb
            https://example.invalid/numb.mp3
        """.trimIndent()
        val preview = PlaylistTextAndFileParser.parse(raw)
        assertEquals(1, preview.tracks.size)
        assertEquals("Linkin Park", preview.tracks[0].artist)
        assertEquals("Numb", preview.tracks[0].title)
        assertEquals(180_000L, preview.tracks[0].durationMs)
    }

    @Test fun rejectsEmptyOrOversizedPayloads() {
        assertThrows(SourceFailure::class.java) { PlaylistTextAndFileParser.parse("just random text without track separators") }
        val oversized = "A — B\n".repeat(PlaylistTextAndFileParser.MAX_BYTES / 4)
        assertThrows(SourceFailure::class.java) { PlaylistTextAndFileParser.parse(oversized) }
    }
}
