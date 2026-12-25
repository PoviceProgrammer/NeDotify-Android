package ru.nedotify.app.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

class AudioFileExporterUnitTest {
    private class FakeMediaStore {
        private var nextId = 1L
        val ops = mutableMapOf<UUID, String>()
        val tracks = mutableMapOf<String, String>()
        val pending = mutableMapOf<String, Boolean>()
        val bytes = mutableMapOf<String, String>()
        val deleted = mutableListOf<String>()
        val renamed = mutableListOf<String>()
        val events = mutableListOf<String>()

        fun insertPending(): String {
            val uri = "content://media/audio/${nextId++}"
            pending[uri] = true
            events += "insert:$uri"
            return uri
        }

        suspend fun publish(
            trackId: String,
            operationId: UUID?,
            payload: String,
            writeHook: suspend (String) -> Unit = {},
            markPublishedResult: Boolean = true,
        ): String = publishAudioExportAtomically(
            trackId = trackId,
            operationId = operationId,
            readOperationUri = ops::get,
            writeOperationUri = { id, uri -> ops[id] = uri; events += "op:$id=$uri" },
            readTrackUri = tracks::get,
            writeTrackUri = { id, uri -> tracks[id] = uri; events += "track:$id=$uri" },
            isPending = pending::get,
            insertPending = ::insertPending,
            writeToUri = { uri ->
                events += "write:$uri"
                writeHook(uri)
                bytes[uri] = payload
            },
            markPublished = { uri ->
                if (!markPublishedResult) return@publishAudioExportAtomically false
                pending[uri] = false
                events += "publish:$uri"
                true
            },
            deleteUri = { uri ->
                pending.remove(uri)
                bytes.remove(uri)
                deleted += uri
                events += "delete:$uri"
            },
            renameBestEffort = { uri ->
                renamed += uri
                events += "rename:$uri"
            },
        )
    }

    @Test fun `different tracks with identical display names get distinct entries`() = runTest {
        val store = FakeMediaStore()
        val first = store.publish("track:1", UUID.randomUUID(), "first-audio")
        val second = store.publish("track:2", UUID.randomUUID(), "second-audio")
        assertTrue(first != second)
        assertEquals("first-audio", store.bytes[first])
        assertEquals("second-audio", store.bytes[second])
        assertEquals(false, store.pending[first])
        assertEquals(false, store.pending[second])
        assertTrue(store.deleted.isEmpty())
    }

    @Test fun `re-exporting same track replaces atomically only after publish`() = runTest {
        val store = FakeMediaStore()
        val first = store.publish("track:1", UUID.randomUUID(), "v1")
        store.events.clear()

        val second = store.publish("track:1", UUID.randomUUID(), "v2")
        assertTrue(first != second)
        assertEquals("v2", store.bytes[second])
        assertEquals(second, store.tracks["track:1"])
        assertEquals(listOf(first), store.deleted)
        assertEquals(listOf(second), store.renamed)
        val publishIndex = store.events.indexOf("publish:$second")
        val trackIndex = store.events.indexOf("track:track:1=$second")
        val deleteIndex = store.events.indexOf("delete:$first")
        assertTrue(publishIndex in 0 until trackIndex)
        assertTrue(trackIndex < deleteIndex)
    }

    @Test fun `failure or cancellation mid-write preserves previously published entry`() = runTest {
        val store = FakeMediaStore()
        val existing = store.publish("track:1", UUID.randomUUID(), "good-v1")

        val ioError = runCatching {
            store.publish("track:1", UUID.randomUUID(), "bad-v2", writeHook = { throw IOException("disk error") })
        }.exceptionOrNull()
        assertTrue(ioError is IOException)
        assertEquals("good-v1", store.bytes[existing])
        assertEquals(false, store.pending[existing])
        assertEquals(existing, store.tracks["track:1"])
        assertFalse(existing in store.deleted)
        assertEquals(1, store.deleted.size)

        val cancelled = runCatching {
            store.publish("track:1", UUID.randomUUID(), "cancelled-v3", writeHook = { throw CancellationException("stop") })
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertEquals("good-v1", store.bytes[existing])
        assertEquals(false, store.pending[existing])
        assertFalse(existing in store.deleted)
        assertEquals(2, store.deleted.size)
    }

    @Test fun `same operationId with already published entry returns idempotently`() = runTest {
        val store = FakeMediaStore()
        val op = UUID.randomUUID()
        val first = store.publish("track:1", op, "v1")
        store.events.clear()
        val replay = store.publish("track:1", op, "v2")
        assertEquals(first, replay)
        assertEquals("v1", store.bytes[first])
        assertTrue(store.events.isEmpty())
    }
}
