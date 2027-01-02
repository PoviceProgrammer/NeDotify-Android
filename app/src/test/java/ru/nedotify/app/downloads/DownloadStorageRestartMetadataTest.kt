package ru.nedotify.app.downloads

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.NavigableSet
import java.util.TreeSet

@androidx.annotation.OptIn(UnstableApi::class)
class DownloadStorageRestartMetadataTest {
    private class ZeroSpanNoOpRemoveCache : Cache {
        val metadataByKey = mutableMapOf<String, DefaultContentMetadata>()
        val cachedBytesByKey = mutableMapOf<String, Long>()
        var removeResourceCalls = 0

        override fun getUid(): Long = 0L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = metadataByKey.keys
        override fun getCacheSpace(): Long = cachedBytesByKey.values.sum()
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = error("unused")
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File = error("unused")
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) {
            removeResourceCalls++
            // Mimics Media3 SimpleCache: when cached spans == 0, removeResource does NOT clear metadata.
            if ((cachedBytesByKey[key] ?: 0L) > 0L) {
                cachedBytesByKey.remove(key)
                metadataByKey.remove(key)
            }
        }
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean =
            (cachedBytesByKey[key] ?: 0L) >= position + length
        override fun getCachedLength(key: String, position: Long, length: Long): Long = 0L
        override fun getCachedBytes(key: String, position: Long, length: Long): Long =
            cachedBytesByKey[key] ?: 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
            val base = metadataByKey[key] ?: DefaultContentMetadata.EMPTY
            metadataByKey[key] = base.copyWithMutationsApplied(mutations)
        }
        override fun getContentMetadata(key: String): ContentMetadata =
            metadataByKey[key] ?: DefaultContentMetadata.EMPTY
    }

    @Test fun `prepareProgressiveCache clears sticky restart metadata even with zero cached spans`() {
        val cache = ZeroSpanNoOpRemoveCache()
        val key = "track|https://example.invalid/audio.m4a"
        cache.applyContentMetadataMutations(
            key,
            ContentMetadataMutations()
                .set(OFFLINE_RESTART_REQUIRED, "1")
                .set(OFFLINE_VALIDATOR, "\"etag-old\""),
        )
        assertEquals(0L, cache.getCachedBytes(key, 0, -1))
        assertTrue(cache.getContentMetadata(key).contains(OFFLINE_RESTART_REQUIRED))

        prepareProgressiveCache(cache, key)

        assertEquals(1, cache.removeResourceCalls)
        assertFalse(cache.getContentMetadata(key).contains(OFFLINE_RESTART_REQUIRED))
        assertFalse(cache.getContentMetadata(key).contains(OFFLINE_VALIDATOR))
    }

    @Test fun `saveCleanStartValidator clears restart flag while updating or removing validator`() {
        val cache = ZeroSpanNoOpRemoveCache()
        val key = "track|https://example.invalid/audio.m4a"
        cache.applyContentMetadataMutations(
            key,
            ContentMetadataMutations()
                .set(OFFLINE_RESTART_REQUIRED, "1")
                .set(OFFLINE_VALIDATOR, "\"etag-old\""),
        )

        saveCleanStartValidator(cache, key, "\"etag-new\"")
        assertFalse(cache.getContentMetadata(key).contains(OFFLINE_RESTART_REQUIRED))
        assertEquals("\"etag-new\"", cache.getContentMetadata(key).get(OFFLINE_VALIDATOR, null as String?))

        cache.applyContentMetadataMutations(key, ContentMetadataMutations().set(OFFLINE_RESTART_REQUIRED, "1"))
        saveCleanStartValidator(cache, key, null)
        assertFalse(cache.getContentMetadata(key).contains(OFFLINE_RESTART_REQUIRED))
        assertFalse(cache.getContentMetadata(key).contains(OFFLINE_VALIDATOR))
    }
}
