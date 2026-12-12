package ru.nedotify.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartSearchTextTest {
    @Test fun unicodeAndWordBoundariesAreFolded() {
        val profile = SmartSearchText.profile("  ＢLÚE — Ёж, двойной  ")

        assertEquals("blue еж двойной", profile.normalized)
        assertEquals(listOf("blue", "еж", "двойной"), profile.words)
        assertEquals("blueеждвойной", profile.compact)
        assertEquals("blue", SmartSearchText.variants("ＢＬＵＥ").first().text)
    }

    @Test fun genericTransliterationWorksInBothDirectionsAndWithinMixedQueries() {
        assertHasVariant("цветы комета", "tsvety kometa")
        assertHasVariant("tsvety kometa", "цветы комета")
        assertHasVariant("мияги", "miyagi")
        assertHasVariant("kometa огонь", "kometa ogon")
        assertHasVariant("kometa огонь", "комета огонь")
        assertEquals("den rozhdeniya", SmartSearchText.latin("День рождения"))
    }

    @Test fun officialSearchSpellingsLeaveTheTrackNameInTheOriginalScript() {
        val spellings = mapOf(
            "медкид" to "madk1d",
            "мадкид" to "madk1d",
            "мад кид" to "madk1d",
            "medkid" to "madk1d",
            "madkid" to "madk1d",
            "med kid" to "madk1d",
            "mad kid" to "madk1d",
            "плейбой карти" to "Playboi Carti",
            "скриптонит" to "Scriptonite",
            "зе викенд" to "The Weeknd",
            "династия мадкид" to "династия madk1d",
        )
        for ((query, canonical) in spellings) {
            val correction = SmartSearchText.variants(query).first()
            assertEquals(query, canonical, correction.text)
            assertEquals(SmartSearchText.VariantKind.ALIAS, correction.kind)
        }
    }

    @Test fun keyboardLayoutRepairsEitherDirectionAndKeepsOtherWords() {
        assertHasVariant("ghbdtn", "привет", SmartSearchText.VariantKind.KEYBOARD_LAYOUT)
        assertHasVariant("руддщ", "hello", SmartSearchText.VariantKind.KEYBOARD_LAYOUT)
        assertHasVariant("nyx ghbdtn", "nyx привет", SmartSearchText.VariantKind.KEYBOARD_LAYOUT)
        assertHasVariant("pfxtv ;lfnm", "зачем ждать", SmartSearchText.VariantKind.KEYBOARD_LAYOUT)
        assertFalse(SmartSearchText.variants("привет").any { it.kind == SmartSearchText.VariantKind.KEYBOARD_LAYOUT })
    }

    @Test fun phoneticKeysAndSpellingTransformationsSupportUnknownArtists() {
        assertTrue(profile("плейбой карти").phonetic.intersect(profile("Playboi Carti").phonetic).isNotEmpty())
        assertTrue(profile("скриптонит").phonetic.intersect(profile("Scriptonite").phonetic).isNotEmpty())
        assertTrue(profile("фото найт").phonetic.intersect(profile("Photo Night").phonetic).isNotEmpty())
        assertEquals(profile("медкид").consonants, profile("madk1d").consonants)
        assertEquals("pink", profile("P!nk").styled)
        assertEquals("neonvista", profile("N30N V1\$TA").styled)
        assertEquals("1979", profile("1979").styled)
        assertEquals("save1", profile("Save 1!").styled)
        assertHasVariant("N30N V1\$TA", "neon vista", SmartSearchText.VariantKind.STYLIZATION)
    }

    @Test fun variantsAreBoundedStableAndUnique() {
        val query = "ＢＬÚＥ мад кид ghbdtn N30N"
        val results = SmartSearchText.variants(query)

        assertEquals(results, SmartSearchText.variants(query))
        assertTrue(results.size in 2..6)
        assertEquals(results.size, results.distinctBy { SmartSearchText.normalize(it.text) }.size)
        assertTrue(results.zipWithNext().all { (first, second) -> first.confidence >= second.confidence })
        assertTrue(SmartSearchText.variants("!!!").isEmpty())
    }

    private fun profile(value: String) = SmartSearchText.profile(value)

    private fun assertHasVariant(
        input: String,
        expected: String,
        kind: SmartSearchText.VariantKind = SmartSearchText.VariantKind.TRANSLITERATION,
    ) {
        val variants = SmartSearchText.variants(input)
        assertTrue("$input: $variants", variants.any { it.text == expected && it.kind == kind })
    }
}
