package ru.nedotify.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/**
 * Shared primitives for source presentation labels, clock-duration parsing,
 * bounded JSON inspection, and surrogate-safe text sanitization (`AUD-061`).
 */
internal object CommonSourceUtils {
    private val clockDurationRegex = Regex("""(\d{1,3}):([0-5]\d)(?::([0-5]\d))?""")

    /** Maps internal source keys (including `spotify` + `itunes_*`) to localized display labels. */
    fun sourceLabel(source: String, sourceId: String = ""): String {
        if (source == "itunes" || (source == "spotify" && sourceId.startsWith("itunes_"))) {
            return "Apple Music / iTunes"
        }
        return when (source) {
            "local" -> "Локальные"
            "vk" -> "VK Музыка"
            "yandex", "yandex-public" -> "Яндекс Музыка"
            "youtube" -> "YouTube Music"
            "soundcloud" -> "SoundCloud"
            "spotify" -> "Spotify"
            "deezer" -> "Deezer"
            "lmusic" -> "LMusic"
            "hitmos" -> "Hitmos"
            "musicbrainz" -> "MusicBrainz"
            else -> source
        }
    }

    /** Parses `mm:ss` or `hh:mm:ss` clock strings into bounded milliseconds (`0..86_400_000`). */
    fun parseClockDurationMs(raw: String, entire: Boolean = false): Long {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return 0L
        val match = (if (entire) clockDurationRegex.matchEntire(trimmed) else clockDurationRegex.find(trimmed))
            ?: return 0L
        val first = match.groupValues[1].toLongOrNull() ?: return 0L
        val second = match.groupValues[2].toLongOrNull() ?: return 0L
        val third = match.groupValues.getOrNull(3)?.takeIf(String::isNotBlank)?.toLongOrNull()
        val seconds = if (third != null) first * 3600 + second * 60 + third else first * 60 + second
        return seconds.coerceIn(0L, 86_400L) * 1_000L
    }

    /** Strips lone UTF-16 surrogates and ISO control chars while keeping code points intact within [limit]. */
    fun sanitizeText(raw: String?, limit: Int): String {
        if (raw.isNullOrEmpty() || limit <= 0) return ""
        val output = StringBuilder()
        var index = 0
        while (index < raw.length) {
            val point = Character.codePointAt(raw, index)
            val count = Character.charCount(point)
            index += count
            if (point in 0xD800..0xDFFF || Character.isISOControl(point)) continue
            if (output.length + count > limit) break
            output.appendCodePoint(point)
        }
        return output.toString().trim()
    }

    /** Lowercases with root locale and folds Cyrillic `ё` -> `е` for consistent matching/sorting. */
    fun foldCyrillicYo(value: String): String =
        value.lowercase(Locale.ROOT).replace('ё', 'е')

    /**
     * Parses a JSON object/array only after enforcing byte length, balanced structure,
     * and maximum nesting depth without recursing blindly on untrusted payloads.
     */
    fun parseBoundedJsonOrNull(
        raw: String,
        maxDepth: Int = ProviderPayload.MAX_DEPTH,
        maxBytes: Int = 4 * 1024 * 1024,
    ): Any? {
        if (raw.length > maxBytes) return null
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in raw) {
            if (quoted) {
                if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
            } else when (char) {
                '"' -> quoted = true
                '[', '{' -> {
                    depth++
                    if (depth > maxDepth) return null
                }
                ']', '}' -> {
                    depth--
                    if (depth < 0) return null
                }
            }
        }
        if (quoted || depth != 0) return null
        return try {
            val tokener = JSONTokener(raw)
            val value = tokener.nextValue()
            if ((value is JSONObject || value is JSONArray) && tokener.nextClean() == 0.toChar()) value else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Traverses a parsed JSON tree with explicit depth and node-count caps.
     * Returning `false` from [visit] prunes descending into children of that node.
     */
    fun walkBoundedJson(
        root: Any?,
        maxDepth: Int = 28,
        maxNodes: Int = 40_000,
        visit: (node: Any, depth: Int) -> Boolean,
    ) {
        if (root == null) return
        val stack = ArrayDeque<Pair<Any, Int>>()
        stack.addLast(root to 0)
        var visited = 0
        while (stack.isNotEmpty() && visited++ < maxNodes) {
            val (node, depth) = stack.removeLast()
            if (depth > maxDepth) continue
            if (!visit(node, depth)) continue
            if (depth == maxDepth) continue
            when (node) {
                is JSONArray -> {
                    for (index in node.length() - 1 downTo 0) {
                        node.opt(index)?.let { child -> stack.addLast(child to (depth + 1)) }
                    }
                }
                is JSONObject -> {
                    val keys = node.keys()
                    val children = mutableListOf<Any>()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        node.opt(key)?.let { children += it }
                    }
                    for (index in children.lastIndex downTo 0) {
                        stack.addLast(children[index] to (depth + 1))
                    }
                }
            }
        }
    }
}
