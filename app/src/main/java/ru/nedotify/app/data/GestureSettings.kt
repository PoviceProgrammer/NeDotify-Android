package ru.nedotify.app.data

import androidx.compose.runtime.Immutable

internal enum class GestureAction(val label: String) {
    NEXT("Следующий трек"),
    PREVIOUS("Предыдущий трек"),
    ENQUEUE("Добавить в очередь"),
    PLAY_NEXT("Играть следующим"),
    FAVORITE("Поставить или убрать лайк"),
    REMOVE("Удалить из очереди"),
    TOGGLE("Воспроизведение / пауза"),
    OFF("Отключить жест"),
}

internal enum class GestureSurface(val label: String, val actions: List<GestureAction>) {
    LIBRARY("Библиотека", listOf(GestureAction.ENQUEUE, GestureAction.PLAY_NEXT, GestureAction.FAVORITE)),
    QUEUE("Очередь", listOf(GestureAction.REMOVE, GestureAction.NEXT, GestureAction.PREVIOUS, GestureAction.FAVORITE, GestureAction.TOGGLE)),
    MINI_PLAYER("Мини-плеер", PLAYER_GESTURE_ACTIONS),
    FULL_PLAYER("Полноэкранный плеер", PLAYER_GESTURE_ACTIONS),
    ARTWORK("Тапы по обложке", PLAYER_GESTURE_ACTIONS),
}

private val PLAYER_GESTURE_ACTIONS = listOf(GestureAction.NEXT, GestureAction.PREVIOUS, GestureAction.FAVORITE, GestureAction.TOGGLE)

internal enum class GestureSlot(val surface: GestureSurface, val label: String, val default: GestureAction) {
    LIBRARY_LEFT(GestureSurface.LIBRARY, "Свайп влево", GestureAction.ENQUEUE),
    LIBRARY_RIGHT(GestureSurface.LIBRARY, "Свайп вправо", GestureAction.FAVORITE),
    QUEUE_LEFT(GestureSurface.QUEUE, "Свайп влево", GestureAction.REMOVE),
    QUEUE_RIGHT(GestureSurface.QUEUE, "Свайп вправо", GestureAction.PREVIOUS),
    MINI_LEFT(GestureSurface.MINI_PLAYER, "Свайп влево", GestureAction.NEXT),
    MINI_RIGHT(GestureSurface.MINI_PLAYER, "Свайп вправо", GestureAction.PREVIOUS),
    FULL_LEFT(GestureSurface.FULL_PLAYER, "Свайп влево", GestureAction.NEXT),
    FULL_RIGHT(GestureSurface.FULL_PLAYER, "Свайп вправо", GestureAction.PREVIOUS),
    DOUBLE_TAP(GestureSurface.ARTWORK, "Двойной тап", GestureAction.FAVORITE),
    TRIPLE_TAP(GestureSurface.ARTWORK, "Тройной тап", GestureAction.NEXT);

    val options get() = surface.actions + GestureAction.OFF
}

@Immutable
internal data class GestureSettings(private val overrides: Map<GestureSlot, GestureAction> = emptyMap()) {
    operator fun get(slot: GestureSlot): GestureAction = overrides[slot] ?: slot.default

    fun withAction(slot: GestureSlot, action: GestureAction): GestureSettings = when {
        action !in slot.options -> this
        action == slot.default -> copy(overrides = overrides - slot)
        else -> copy(overrides = overrides + (slot to action))
    }

    fun encode(): String = GestureSlot.entries.filter(overrides::containsKey)
        .joinToString("|") { slot -> "${slot.name}=${get(slot).name}" }

    companion object {
        fun decode(encoded: String?): GestureSettings = encoded.orEmpty().split('|').fold(GestureSettings()) { result, pair ->
            val slot = GestureSlot.entries.firstOrNull { it.name == pair.substringBefore('=') }
            val action = GestureAction.entries.firstOrNull { it.name == pair.substringAfter('=', "") }
            if (slot != null && action != null) result.withAction(slot, action) else result
        }
    }
}
