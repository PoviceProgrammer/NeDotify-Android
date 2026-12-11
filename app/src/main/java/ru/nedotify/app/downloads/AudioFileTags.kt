package ru.nedotify.app.downloads

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Writes standard iTunes tags into the trailing movie box produced by the export muxer. */
internal fun writeAudioFileTags(file: File, title: String, artist: String, album: String, jpeg: ByteArray?) {
    val items = mutableListOf<ByteArray>()
    fun text(key: String, value: String) {
        if (value.isNotBlank()) items += box(key, box("data", ints(1, 0), truncateUtf16Safe(value, 4096).toByteArray()))
    }
    text("©nam", title)
    text("©ART", artist)
    text("©alb", album)
    if (jpeg != null) items += box("covr", box("data", ints(13, 0), jpeg))
    val handler = box("hdlr", ints(0, 0), type("mdir"), type("appl"), ints(0, 0), byteArrayOf(0))
    val tags = box("udta", box("meta", ints(0), handler, box("ilst", *items.toTypedArray())))

    RandomAccessFile(file, "rw").use { mp4 ->
        val end = mp4.length()
        var offset = 0L
        while (end - offset >= 8L) {
            mp4.seek(offset)
            val size32 = mp4.readInt().toLong() and 0xffffffffL
            val kind = mp4.readInt()
            val size = when (size32) {
                0L -> end - offset
                1L -> if (end - offset >= 16) mp4.readLong() else break
                else -> size32
            }
            if (size < (if (size32 == 1L) 16 else 8) || size > end - offset) break
            if (kind == 0x6d6f6f76 && size32 > 1 && offset + size == end && size + tags.size <= Int.MAX_VALUE) {
                // Only grow the last box: all existing chunk offsets stay valid.
                mp4.seek(end)
                mp4.write(tags)
                mp4.seek(offset)
                mp4.writeInt((size + tags.size).toInt())
                return
            }
            offset += size
        }
        throw IOException("Не удалось записать теги аудиофайла")
    }
}

private fun type(value: String) = value.toByteArray(Charsets.ISO_8859_1)

private fun ints(vararg values: Int): ByteArray =
    ByteBuffer.allocate(values.size * Int.SIZE_BYTES).apply { values.forEach { putInt(it) } }.array()

private fun box(kind: String, vararg fields: ByteArray): ByteArray =
    ByteBuffer.allocate(8 + fields.sumOf { it.size }).apply {
        putInt(capacity())
        put(type(kind))
        fields.forEach { put(it) }
    }.array()

internal fun truncateUtf16Safe(value: String, maxChars: Int): String {
    if (maxChars <= 0) return ""
    if (value.length <= maxChars) return value
    val end = if (Character.isHighSurrogate(value[maxChars - 1])) maxChars - 1 else maxChars
    return value.substring(0, end)
}

internal fun audioExportName(artist: String, title: String): String {
    fun clean(value: String, fallback: String): String = truncateUtf16Safe(
        value
            .replace(Regex("""[\p{C}<>:"/\\|?*]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '.'),
        38,
    )
        .trimEnd(' ', '.')
        .ifBlank { fallback }
    return "${clean(artist, "Неизвестный исполнитель")} - ${clean(title, "Без названия")}.m4a"
}
