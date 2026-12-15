package ru.nedotify.app.data

import androidx.compose.runtime.Immutable

/**
 * Макет основного экрана плеера.
 */
enum class PlayerStyle(val storageKey: String) {
    STANDARD("standard"),
    VINYL("vinyl"),
    LARGE("large");

    companion object {
        fun fromKey(key: String?): PlayerStyle =
            entries.firstOrNull { it.storageKey == key } ?: STANDARD
    }
}

/**
 * Режим динамического фона полноэкранного плеера.
 */
enum class PlayerBackgroundStyle(val storageKey: String) {
    NONE("none"),
    TINT("tint"),
    BLENDED("blended"),
    COVER("cover"),
    COLOR("color");

    companion object {
        fun fromKey(key: String?): PlayerBackgroundStyle =
            entries.firstOrNull { it.storageKey == key } ?: TINT
    }
}

/**
 * Отображение блока очереди на экране плеера.
 */
enum class PlayerQueueStyle(val storageKey: String) {
    COMPACT("compact"),
    EXPANDED("expanded");

    companion object {
        fun fromKey(key: String?): PlayerQueueStyle =
            entries.firstOrNull { it.storageKey == key } ?: COMPACT
    }
}

/**
 * Горизонтальное выравнивание блока «Название + Исполнитель» в плеере.
 */
enum class PlayerTitleAlignment(val storageKey: String) {
    START("start"),
    CENTER("center"),
    END("end");

    companion object {
        fun fromKey(key: String?): PlayerTitleAlignment =
            entries.firstOrNull { it.storageKey == key } ?: CENTER
    }
}

/**
 * Визуальный стиль полосы перемотки (ползунка) плеера.
 */
enum class PlayerSeekBarStyle(val storageKey: String) {
    CLASSIC("classic"),
    THIN("thin"),
    SMOOTH("smooth"),
    WAVY("wavy"),
    SHIMMER("shimmer"),
    WAVEFORM("waveform"),
    LIVE_WAVE("live_wave");

    companion object {
        fun fromKey(key: String?): PlayerSeekBarStyle =
            entries.firstOrNull { it.storageKey == key } ?: CLASSIC
    }
}

/**
 * Форма центральной кнопки воспроизведения/паузы в плеере.
 */
enum class PlayerPlayButtonShape(val storageKey: String) {
    CIRCLE("circle"),
    SQUARE("square"),
    CLEAN("clean");

    companion object {
        fun fromKey(key: String?): PlayerPlayButtonShape =
            entries.firstOrNull { it.storageKey == key } ?: CLEAN
    }
}

/**
 * Единая реактивная модель кастомизации полноэкранного плеера.
 * Хранится локально в DataStore и мгновенно применяется в UI без перезапуска.
 */
@Immutable
data class PlayerCustomizationState(
    val style: PlayerStyle = PlayerStyle.STANDARD,
    val backgroundStyle: PlayerBackgroundStyle = PlayerBackgroundStyle.TINT,
    val queueStyle: PlayerQueueStyle = PlayerQueueStyle.COMPACT,
    val titleAlignment: PlayerTitleAlignment = PlayerTitleAlignment.CENTER,
    val seekBarStyle: PlayerSeekBarStyle = PlayerSeekBarStyle.CLASSIC,
    val playButtonShape: PlayerPlayButtonShape = PlayerPlayButtonShape.CLEAN,
    val coverInCover: Boolean = false,
)
