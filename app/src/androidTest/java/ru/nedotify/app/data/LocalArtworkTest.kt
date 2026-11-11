package ru.nedotify.app.data

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class LocalArtworkTest {
    @Test fun removalOnlyTouchesValidatedAppArtwork() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val directory=File(context.cacheDir,"artwork-removal-${UUID.randomUUID()}").apply {check(mkdirs())}
        val isolated=object:android.content.ContextWrapper(context){override fun getFilesDir()=directory}
        try {
            val valid=File(directory,"artwork/${"a".repeat(64)}.img").apply {parentFile!!.mkdirs();writeText("cover")}
            val unrelated=File(directory,"private.img").apply {writeText("private")}
            LocalAudioMetadata.removeArtwork(isolated,unrelated.toURI().toString());assertTrue(unrelated.isFile)
            LocalAudioMetadata.removeArtwork(isolated,valid.toURI().toString());assertFalse(valid.exists())
        } finally {directory.deleteRecursively()}
    }
    @Test fun partialCoverLeftByAnInterruptedScanIsReplacedWithCompleteBytes() {
        val directory=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"artwork-test-${UUID.randomUUID()}").apply {check(mkdirs())}
        try {
            val file=File(directory,"cover.img").apply {writeBytes(byteArrayOf(1,2))}
            val complete=ByteArray(4096){(it%251).toByte()}
            LocalAudioMetadata.saveArtwork(file,complete)
            assertArrayEquals(complete,file.readBytes())
            LocalAudioMetadata.saveArtwork(file,complete)
            assertArrayEquals(complete,file.readBytes())
            assertEquals(listOf("cover.img"),directory.listFiles()!!.map {it.name})
        } finally {directory.deleteRecursively()}
    }
}
