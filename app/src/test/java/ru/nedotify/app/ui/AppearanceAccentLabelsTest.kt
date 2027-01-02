package ru.nedotify.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.nedotify.app.data.PreferenceValues

class AppearanceAccentLabelsTest {
    @Test
    fun accentLabelsMatchTheDesignReference() {
        val expected = listOf(
            "track" to "Спектр",
            "neutral" to "Туман",
            "amoled" to "Полночь",
            "blue" to "Лазурь",
            "mint" to "Эвкалипт",
            "violet" to "Аметист",
            "floral" to "Сакура",
            "sand" to "Дюна",
            "cyan" to "Лагуна",
            "sunset" to "Янтарь",
            "graphite" to "Антрацит",
            "system" to "Синхро",
        )
        assertEquals(expected.map { it.first }, PreferenceValues.accents)
        expected.forEach { (id, label) ->
            assertEquals(label, appearanceAccentLabel(id))
        }
    }
}
