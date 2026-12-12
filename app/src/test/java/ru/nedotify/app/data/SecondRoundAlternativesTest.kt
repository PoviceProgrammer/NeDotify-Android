package ru.nedotify.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SecondRoundAlternativesTest {
    private fun variant(text: String, kind: SmartSearchText.VariantKind) =
        SmartSearchText.Variant(text, 0.85, kind)

    @Test fun transliterationKeepsAGuaranteedSlotWhenSuggestionAndRepairFillTheRound() {
        val variants = listOf(
            variant("tsvety", SmartSearchText.VariantKind.TRANSLITERATION),
            variant("цветы!", SmartSearchText.VariantKind.STYLIZATION),
            variant("tsvety alt", SmartSearchText.VariantKind.TRANSLITERATION),
        )
        val alternatives = secondRoundAlternatives(
            term = "цветы",
            suggested = "цветы cometa",
            repaired = "repair text",
            composed = null,
            variants = variants,
        )
        assertEquals(3, alternatives.size)
        assertEquals("цветы cometa", alternatives[0])
        assertEquals("repair text", alternatives[1])
        assertEquals("tsvety", alternatives[2])
    }

    @Test fun transliterationReplacesTheThirdPriorityEntryOnlyWhenSaturated() {
        val variants = listOf(variant("medkid", SmartSearchText.VariantKind.TRANSLITERATION))
        val alternatives = secondRoundAlternatives(
            term = "медкид",
            suggested = "suggested text",
            repaired = "repaired text",
            composed = "composed text",
            variants = variants,
        )
        assertEquals(listOf("suggested text", "repaired text", "medkid"), alternatives)
    }

    @Test fun transliterationIsPlacedBeforeOtherVariants() {
        val variants = listOf(
            variant("styled alternative", SmartSearchText.VariantKind.STYLIZATION),
            variant("transliterated", SmartSearchText.VariantKind.TRANSLITERATION),
            variant("normalized", SmartSearchText.VariantKind.NORMALIZED),
        )
        val alternatives = secondRoundAlternatives(
            term = "исходный запрос",
            suggested = null,
            repaired = null,
            composed = null,
            variants = variants,
        )
        assertEquals("transliterated", alternatives.first())
        assertTrue(alternatives.size <= 3)
    }

    @Test fun duplicatesAndTheTermItselfAreDropped() {
        val variants = listOf(
            variant("same text", SmartSearchText.VariantKind.TRANSLITERATION),
            variant("исходный запрос", SmartSearchText.VariantKind.NORMALIZED),
        )
        val alternatives = secondRoundAlternatives(
            term = "исходный запрос",
            suggested = "same text",
            repaired = "SAME TEXT",
            composed = null,
            variants = variants,
        )
        assertEquals(listOf("same text"), alternatives)
    }
}
