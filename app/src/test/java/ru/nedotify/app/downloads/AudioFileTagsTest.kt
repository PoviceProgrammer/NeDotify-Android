package ru.nedotify.app.downloads

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files

class AudioFileTagsTest {
    private fun mp4Box(kind: String, vararg payloads: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + payloads.sumOf { it.size }).apply {
            putInt(capacity())
            put(kind.toByteArray(Charsets.ISO_8859_1))
            payloads.forEach(::put)
        }.array()

    private fun parseTopBoxes(bytes: ByteArray): List<Pair<String, ByteArray>> {
        val out = mutableListOf<Pair<String, ByteArray>>()
        var offset = 0
        while (offset < bytes.size) {
            val size = ByteBuffer.wrap(bytes, offset, 4).int
            val kind = String(bytes, offset + 4, 4, Charsets.ISO_8859_1)
            out += kind to bytes.copyOfRange(offset + 8, offset + size)
            offset += size
        }
        return out
    }

    private fun withTempMp4(bytes: ByteArray, block: (File) -> Unit) {
        val file = Files.createTempFile("tags-test-", ".m4a").toFile()
        try {
            file.writeBytes(bytes)
            block(file)
        } finally {
            file.delete()
        }
    }

    @Test fun `trailing moov without udta gets a single udta with tags`() {
        val mvhd = mp4Box("mvhd", ByteArray(16) { 1 })
        val mp4 = mp4Box("ftyp", ByteArray(8)) + mp4Box("mdat", ByteArray(12) { 2 }) + mp4Box("moov", mvhd)
        withTempMp4(mp4) { file ->
            writeAudioFileTags(file, "New Title", "Artist", "Album", byteArrayOf(1, 2, 3))
            val top = parseTopBoxes(file.readBytes())
            assertEquals(listOf("ftyp", "mdat", "moov"), top.map { it.first })
            val moovChildren = parseTopBoxes(top[2].second)
            assertEquals(listOf("mvhd", "udta"), moovChildren.map { it.first })
            val udtaText = moovChildren[1].second.toString(Charsets.UTF_8)
            assertTrue(udtaText.contains("New Title"))
            assertTrue(udtaText.contains("Artist"))
            assertTrue(udtaText.contains("Album"))
        }
    }

    @Test fun `existing udta merges non-meta children and avoids duplicate udta`() {
        val mvhd = mp4Box("mvhd", ByteArray(8) { 7 })
        val oldMeta = mp4Box("meta", ByteArray(4), mp4Box("ilst", "Old Title".toByteArray()))
        val customXtra = mp4Box("Xtra", "keep-me".toByteArray())
        val existingUdta = mp4Box("udta", customXtra, oldMeta)
        val mp4 = mp4Box("ftyp", ByteArray(8)) + mp4Box("mdat", ByteArray(8)) + mp4Box("moov", mvhd, existingUdta)
        withTempMp4(mp4) { file ->
            writeAudioFileTags(file, "Fresh Title", "Fresh Artist", "", null)
            val top = parseTopBoxes(file.readBytes())
            val moovChildren = parseTopBoxes(top.last().second)
            assertEquals(listOf("mvhd", "udta"), moovChildren.map { it.first })
            assertEquals(1, moovChildren.count { it.first == "udta" })
            val udtaChildren = parseTopBoxes(moovChildren[1].second)
            assertEquals(listOf("Xtra", "meta"), udtaChildren.map { it.first })
            assertArrayEquals("keep-me".toByteArray(), udtaChildren[0].second)
            val metaText = udtaChildren[1].second.toString(Charsets.UTF_8)
            assertTrue(metaText.contains("Fresh Title"))
            assertTrue(!metaText.contains("Old Title"))
        }
    }

    @Test fun `trailing moov with size32 zero succeeds and writes explicit size`() {
        val mvhd = mp4Box("mvhd", ByteArray(8) { 3 })
        val moovZero = ByteBuffer.allocate(8 + mvhd.size).apply {
            putInt(0)
            put("moov".toByteArray(Charsets.ISO_8859_1))
            put(mvhd)
        }.array()
        val mp4 = mp4Box("ftyp", ByteArray(8)) + moovZero
        withTempMp4(mp4) { file ->
            writeAudioFileTags(file, "Zero Size", "Artist", "", null)
            val top = parseTopBoxes(file.readBytes())
            assertEquals(listOf("ftyp", "moov"), top.map { it.first })
            val moovChildren = parseTopBoxes(top[1].second)
            assertEquals(listOf("mvhd", "udta"), moovChildren.map { it.first })
            assertTrue(moovChildren[1].second.toString(Charsets.UTF_8).contains("Zero Size"))
        }
    }

    @Test fun `moov followed by free box succeeds without throwing`() {
        val mvhd = mp4Box("mvhd", ByteArray(8) { 4 })
        val mp4 = mp4Box("ftyp", ByteArray(8)) + mp4Box("moov", mvhd) + mp4Box("free", ByteArray(16))
        withTempMp4(mp4) { file ->
            writeAudioFileTags(file, "After Free", "Artist", "", null)
            val top = parseTopBoxes(file.readBytes())
            assertEquals(listOf("ftyp", "moov"), top.map { it.first })
            val moovChildren = parseTopBoxes(top[1].second)
            assertEquals(listOf("mvhd", "udta"), moovChildren.map { it.first })
            assertTrue(moovChildren[1].second.toString(Charsets.UTF_8).contains("After Free"))
        }
    }

    @Test fun `fast-start moov followed by mdat returns gracefully leaving mdat intact`() {
        val mdatPayload = byteArrayOf(10, 20, 30, 40, 50)
        val mp4 = mp4Box("ftyp", ByteArray(8)) + mp4Box("moov", mp4Box("mvhd", ByteArray(8))) + mp4Box("mdat", mdatPayload)
        withTempMp4(mp4) { file ->
            writeAudioFileTags(file, "Fast Start", "Artist", "", null)
            val top = parseTopBoxes(file.readBytes())
            assertEquals(listOf("ftyp", "moov", "mdat"), top.map { it.first })
            assertArrayEquals(mdatPayload, top[2].second)
            assertEquals(mp4.size, file.length().toInt())
        }
    }
}
