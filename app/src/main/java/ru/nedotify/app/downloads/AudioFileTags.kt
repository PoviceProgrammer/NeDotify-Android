package ru.nedotify.app.downloads

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

private const val BOX_MOOV = 0x6d6f6f76
private const val BOX_FREE = 0x66726565
private const val BOX_SKIP = 0x736b6970
private const val BOX_UDTA = 0x75647461
private const val BOX_META = 0x6d657461
private const val MAX_MOOV_BYTES = 64 * 1024 * 1024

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

    RandomAccessFile(file, "rw").use { mp4 ->
        val end = mp4.length()
        var offset = 0L
        var moovOffset = -1L
        var moovSize = -1L
        var moovHeaderSize = -1
        while (offset < end) {
            if (end - offset < 8L) return
            mp4.seek(offset)
            val size32 = mp4.readInt().toLong() and 0xffffffffL
            val kind = mp4.readInt()
            val headerSize = if (size32 == 1L) 16 else 8
            val size = when (size32) {
                0L -> end - offset
                1L -> if (end - offset >= 16L) mp4.readLong() else return
                else -> size32
            }
            if (size < headerSize || size > end - offset) return
            if (moovOffset < 0L) {
                if (kind == BOX_MOOV) {
                    moovOffset = offset
                    moovSize = size
                    moovHeaderSize = headerSize
                }
            } else if (kind != BOX_FREE && kind != BOX_SKIP) {
                return
            }
            offset += size
        }
        if (moovOffset < 0L) return
        val payloadSize = moovSize - moovHeaderSize
        if (payloadSize < 0L || payloadSize > MAX_MOOV_BYTES) return
        val moovPayload = ByteArray(payloadSize.toInt())
        mp4.seek(moovOffset + moovHeaderSize)
        mp4.readFully(moovPayload)

        val moovChildren = parseBoxes(moovPayload) ?: return
        val keptMoovChildren = mutableListOf<ByteArray>()
        val keptUdtaChildren = mutableListOf<ByteArray>()
        for (child in moovChildren) {
            if (child.kind == BOX_UDTA) {
                val udtaChildren = parseBoxes(child.payload())
                if (udtaChildren != null) {
                    for (udtaChild in udtaChildren) {
                        if (udtaChild.kind != BOX_META) keptUdtaChildren += udtaChild.explicitSizeRaw()
                    }
                }
            } else {
                keptMoovChildren += child.explicitSizeRaw()
            }
        }
        val newMeta = box("meta", ints(0), handler, box("ilst", *items.toTypedArray()))
        val newUdta = box("udta", *keptUdtaChildren.toTypedArray(), newMeta)
        val newMoovChildren = keptMoovChildren + newUdta
        val newPayloadSize = newMoovChildren.sumOf { it.size.toLong() }
        val useExtendedHeader = 8L + newPayloadSize > 0xffffffffL
        val newHeaderSize = if (useExtendedHeader) 16 else 8
        val newTotalSize = newHeaderSize + newPayloadSize

        mp4.seek(moovOffset)
        if (useExtendedHeader) {
            mp4.writeInt(1)
            mp4.writeInt(BOX_MOOV)
            mp4.writeLong(newTotalSize)
        } else {
            mp4.writeInt(newTotalSize.toInt())
            mp4.writeInt(BOX_MOOV)
        }
        for (child in newMoovChildren) {
            mp4.write(child)
        }
        mp4.setLength(moovOffset + newTotalSize)
    }
}

private class Mp4Box(val kind: Int, val raw: ByteArray, val headerSize: Int, private val implicitSize: Boolean) {
    fun payload(): ByteArray = raw.copyOfRange(headerSize, raw.size)

    fun explicitSizeRaw(): ByteArray {
        if (!implicitSize) return raw
        return raw.copyOf().also { copy ->
            ByteBuffer.wrap(copy, 0, Int.SIZE_BYTES).putInt(copy.size)
        }
    }
}

private fun parseBoxes(bytes: ByteArray): List<Mp4Box>? {
    val result = mutableListOf<Mp4Box>()
    val end = bytes.size
    var offset = 0
    while (offset < end) {
        if (end - offset < 8) return null
        val buffer = ByteBuffer.wrap(bytes, offset, end - offset)
        val size32 = buffer.int.toLong() and 0xffffffffL
        val kind = buffer.int
        val headerSize = if (size32 == 1L) 16 else 8
        val size = when (size32) {
            0L -> (end - offset).toLong()
            1L -> if (end - offset >= 16) buffer.long else return null
            else -> size32
        }
        if (size < headerSize || size > (end - offset).toLong()) return null
        val boxSize = size.toInt()
        result += Mp4Box(kind, bytes.copyOfRange(offset, offset + boxSize), headerSize, implicitSize = size32 == 0L)
        offset += boxSize
    }
    return result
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
