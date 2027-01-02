package ru.nedotify.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Parses pasted VK track lists and local text/M3U/M3U8 playlist files into a [ParsedPlaylistPreview].
 *
 * Supports:
 * - `#PLAYLIST:<name>` header and `#EXTINF:<seconds>,<artist> - <title>` entries
 * - Single-line `Artist — Title` / `Artist - Title` with optional leading numbering (`1. `) and trailing duration (`3:24`)
 * - Three-line VK copy-paste blocks (`Title` / `Artist` / `mm:ss`)
 */
internal object PlaylistTextAndFileParser {
    const val MAX_BYTES = 4 * 1024 * 1024

    private val leadingNumber = Regex("""^\s*\d{1,4}[.)]\s+""")
    private val trailingClock = Regex("""\s+(\d{1,3}):([0-5]\d)(?::([0-5]\d))?\s*$""")
    private val exactClock = Regex("""^\s*(\d{1,3}):([0-5]\d)(?::([0-5]\d))?\s*$""")
    private val spacedSeparator = Regex("""\s+[—–-]\s+""")
    private val dashSeparator = Regex("""\s*[—–]\s*""")
    private val extInfPattern = Regex("""^#EXTINF:(-?\d+(?:\.\d+)?)(?:\s+[^,]*)?,(.*)$""")

    private data class ParsedItem(val artist: String, val title: String, val durationMs: Long)

    fun parse(
        rawText: String,
        customTitle: String = "",
        defaultTitle: String = "Плейлист VK Музыки",
    ): ParsedPlaylistPreview {
        val cleanInput = rawText.removePrefix("\uFEFF")
        if (cleanInput.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            throw SourceFailure("Файл или список слишком большой (максимум 4 МБ)")
        }

        val lines = cleanInput.lineSequence().map { it.trim() }.toList()
        var headerTitle = ""
        val collected = mutableListOf<ParsedItem>()
        var pendingExtInf: Pair<String, Long>? = null
        val plainBuffer = mutableListOf<String>()

        fun flushPlainBuffer() {
            var i = 0
            while (i < plainBuffer.size) {
                val line = plainBuffer[i]
                val single = parseSingleLine(line)
                if (single != null) {
                    collected += single
                    i++
                    continue
                }
                if (i + 2 < plainBuffer.size) {
                    val next = plainBuffer[i + 1]
                    val maybeClock = exactClock.matchEntire(plainBuffer[i + 2])
                    if (maybeClock != null && parseSingleLine(next) == null && exactClock.matchEntire(next) == null) {
                        val title = CatalogParsers.text(leadingNumber.replace(line, ""), 500)
                        val artist = CatalogParsers.text(next, 300)
                        if (title.isNotBlank() && artist.isNotBlank()) {
                            collected += ParsedItem(artist, title, clockMatchToMs(maybeClock))
                            i += 3
                            continue
                        }
                    }
                }
                i++
            }
            plainBuffer.clear()
        }

        for (line in lines) {
            if (line.isEmpty()) {
                flushPlainBuffer()
                continue
            }
            if (line.startsWith("#PLAYLIST:", ignoreCase = true)) {
                val candidate = CatalogParsers.text(line.substringAfter(':'), 120)
                if (candidate.isNotBlank() && headerTitle.isBlank()) headerTitle = candidate
                continue
            }
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                flushPlainBuffer()
                pendingExtInf?.let { (label, dur) -> parseSingleLine(label, dur)?.let(collected::add) }
                pendingExtInf = parseExtInf(line)
                continue
            }
            if (line.startsWith("#")) {
                continue
            }
            val ext = pendingExtInf
            if (ext != null) {
                pendingExtInf = null
                parseSingleLine(ext.first, ext.second)?.let(collected::add)
                continue
            }
            plainBuffer += line
        }
        pendingExtInf?.let { (label, dur) -> parseSingleLine(label, dur)?.let(collected::add) }
        flushPlainBuffer()

        val deduped = linkedMapOf<Pair<String, String>, ParsedItem>()
        for (item in collected) {
            val key = item.artist.lowercase() to item.title.lowercase()
            val existing = deduped[key]
            if (existing == null || (existing.durationMs == 0L && item.durationMs > 0L)) {
                deduped[key] = item
            }
            if (deduped.size > CatalogImportController.MAX_ITEMS) break
        }

        val tracks = deduped.values.mapIndexed { index, item ->
            CatalogTrack(
                provider = "vk",
                id = "list_$index",
                title = item.title,
                artists = listOf(item.artist),
                durationMs = item.durationMs,
            )
        }
        if (tracks.isEmpty()) {
            throw SourceFailure("Добавьте треки в формате «Исполнитель — Название», по одному на строку")
        }
        val title = CatalogParsers.text(customTitle, 120)
            .ifBlank { headerTitle }
            .ifBlank { CatalogParsers.text(defaultTitle, 120) }
            .ifBlank { "Плейлист VK Музыки" }
        return playlistPreview("vk", title, tracks)
    }

    private fun parseExtInf(line: String): Pair<String, Long>? {
        val match = extInfPattern.matchEntire(line) ?: return null
        val seconds = match.groupValues[1].toDoubleOrNull()?.toLong()?.coerceIn(0L, 86_400L) ?: 0L
        return match.groupValues[2].trim() to seconds * 1_000L
    }

    private fun parseSingleLine(rawLine: String, fallbackDurationMs: Long = 0L): ParsedItem? {
        var line = leadingNumber.replace(rawLine.trim(), "")
        var durationMs = fallbackDurationMs
        trailingClock.find(line)?.let { match ->
            durationMs = clockMatchToMs(match)
            line = line.substring(0, match.range.first).trim()
        }
        val parts = when {
            spacedSeparator.containsMatchIn(line) -> line.split(spacedSeparator, limit = 2)
            dashSeparator.containsMatchIn(line) -> line.split(dashSeparator, limit = 2)
            else -> return null
        }
        if (parts.size != 2) return null
        val artist = CatalogParsers.text(parts[0], 300)
        val title = CatalogParsers.text(parts[1], 500)
        if (artist.isBlank() || title.isBlank()) return null
        return ParsedItem(artist, title, durationMs)
    }

    private fun clockMatchToMs(match: MatchResult): Long {
        val a = match.groupValues[1].toLongOrNull() ?: return 0L
        val b = match.groupValues[2].toLongOrNull() ?: return 0L
        val c = match.groupValues.getOrNull(3)?.takeIf(String::isNotBlank)?.toLongOrNull()
        val seconds = if (c != null) a * 3600 + b * 60 + c else a * 60 + b
        return seconds.coerceIn(0L, 86_400L) * 1_000L
    }

    fun readDocument(context: Context, uri: Uri, customTitle: String = ""): Pair<String, ParsedPlaylistPreview> {
        var displayName = ""
        var declaredSize = -1L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                displayName = cursor.getString(0).orEmpty().trim()
                if (!cursor.isNull(1)) declaredSize = cursor.getLong(1)
            }
        }
        if (declaredSize > MAX_BYTES) {
            throw SourceFailure("Файл слишком большой (максимум 4 МБ)")
        }
        val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension.isNotEmpty() && '.' in displayName && extension !in setOf("txt", "m3u", "m3u8")) {
            throw SourceFailure("Выберите файл формата TXT, M3U или M3U8")
        }
        val bytes = ByteArrayOutputStream()
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (bytes.size().toLong() + count > MAX_BYTES) {
                    throw SourceFailure("Файл слишком большой (максимум 4 МБ)")
                }
                for (i in 0 until count) {
                    if (buffer[i] == 0.toByte()) throw SourceFailure("Файл не похож на текстовый список или M3U")
                }
                bytes.write(buffer, 0, count)
            }
        } ?: throw SourceFailure("Не удалось открыть выбранный файл")
        val content = bytes.toString(Charsets.UTF_8.name())
        val baseName = displayName.substringBeforeLast('.').takeIf { it.isNotBlank() } ?: "Плейлист VK Музыки"
        return displayName.ifBlank { baseName } to parse(content, customTitle, baseName)
    }
}
