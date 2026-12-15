package ru.nedotify.app.data

import androidx.compose.runtime.Immutable

/**
 * Визуальный стиль (компоновка) мини-плеера.
 */
enum class MiniPlayerStyle(val storageKey: String, val label: String) {
    CAPSULE("capsule", "Капсула"),
    STANDARD("standard", "Стандартный"),
    MINIMAL("minimal", "Минимализм"),
    DECK("deck", "Колода");

    companion object {
        fun fromKey(key: String?): MiniPlayerStyle =
            entries.firstOrNull { it.storageKey == key } ?: CAPSULE
    }
}

/**
 * Фоновое оформление мини-плеера.
 */
enum class MiniPlayerBackground(
    val storageKey: String,
    val label: String,
    val description: String,
) {
    DEFAULT("default", "Стандартный", "Обычный фон приложения"),
    COVER_COLOR("cover_color", "Цвет обложки", "Адаптивный цвет под обложку трека"),
    COVER_BLUR("cover_blur", "Сама обложка", "Размытая обложка на весь фон");

    companion object {
        fun fromKey(key: String?): MiniPlayerBackground =
            entries.firstOrNull { it.storageKey == key } ?: COVER_COLOR
    }
}

/**
 * Форма обложки трека в мини-плеере.
 */
enum class MiniPlayerCoverShape(
    val storageKey: String,
    val label: String,
    val description: String,
) {
    ROUNDED("rounded", "Закругленная", "Закругленный квадрат"),
    CIRCLE("circle", "Круг", "Круглая обложка плеера"),
    HIDDEN("hidden", "Скрыть", "Без отображения обложки");

    companion object {
        fun fromKey(key: String?): MiniPlayerCoverShape =
            entries.firstOrNull { it.storageKey == key } ?: CIRCLE
    }
}

/**
 * Радиус скругления границ мини-плеера.
 * Значение [radiusDp] == null соответствует полностью круглой капсуле (50%).
 */
enum class MiniPlayerCornerRadius(
    val storageKey: String,
    val label: String,
    val description: String,
    val radiusDp: Int?,
) {
    NONE("none", "Нет", "Острые углы (0px)", 0),
    SOFT("soft", "Мягкое", "Легкое скругление (8px)", 8),
    ROUNDED("rounded", "Закругленное", "Выраженное скругление (16px)", 16),
    PILL("pill", "Круглое", "Полностью круглая капсула", null);

    companion object {
        fun fromKey(key: String?): MiniPlayerCornerRadius =
            entries.firstOrNull { it.storageKey == key } ?: PILL
    }
}

/**
 * Вариант отображения прогресса воспроизведения в мини-плеере.
 */
enum class MiniPlayerProgressIndicator(
    val storageKey: String,
    val label: String,
    val description: String,
) {
    NONE("none", "Нет", "Без индикации прогресса"),
    BOTTOM_LINE("bottom_line", "Линия внизу", "Тонкая полоса по нижнему краю"),
    BACKGROUND_FILL("background_fill", "Заливка фона", "Фон заполняется цветом по мере прослушивания"),
    COVER_RING("cover_ring", "Кольцо на обложке", "Круговой индикатор вокруг обложки");

    companion object {
        fun fromKey(key: String?): MiniPlayerProgressIndicator =
            entries.firstOrNull { it.storageKey == key } ?: BACKGROUND_FILL
    }
}

/**
 * Точечная подмена параметров мини-плеера для живого предпросмотра.
 * Любое поле со значением null наследуется из активной конфигурации [MiniPlayerConfig].
 */
@Immutable
data class MiniPlayerOverrides(
    val style: MiniPlayerStyle? = null,
    val background: MiniPlayerBackground? = null,
    val coverShape: MiniPlayerCoverShape? = null,
    val cornerRadius: MiniPlayerCornerRadius? = null,
    val progressIndicator: MiniPlayerProgressIndicator? = null,
) {
    companion object {
        val None = MiniPlayerOverrides()
    }
}

/**
 * Единая реактивная модель конфигурации мини-плеера.
 * Хранится локально в DataStore и применяется мгновенно в UI и живом предпросмотре.
 */
@Immutable
data class MiniPlayerConfig(
    val style: MiniPlayerStyle = MiniPlayerStyle.CAPSULE,
    val background: MiniPlayerBackground = MiniPlayerBackground.COVER_COLOR,
    val coverShape: MiniPlayerCoverShape = MiniPlayerCoverShape.CIRCLE,
    val cornerRadius: MiniPlayerCornerRadius = MiniPlayerCornerRadius.PILL,
    val progressIndicator: MiniPlayerProgressIndicator = MiniPlayerProgressIndicator.BACKGROUND_FILL,
) {
    fun applyOverrides(overrides: MiniPlayerOverrides): MiniPlayerConfig =
        if (overrides == MiniPlayerOverrides.None) {
            this
        } else {
            copy(
                style = overrides.style ?: style,
                background = overrides.background ?: background,
                coverShape = overrides.coverShape ?: coverShape,
                cornerRadius = overrides.cornerRadius ?: cornerRadius,
                progressIndicator = overrides.progressIndicator ?: progressIndicator,
            )
        }
}
