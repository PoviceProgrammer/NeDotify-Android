package ru.nedotify.app.data

import android.content.Context
import android.os.StatFs
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.nedotify.app.NeDotifyApp
import java.io.File

enum class CacheCategory {
    AUDIO_CACHE,
    ARTWORK,
    LYRICS,
    OTHER,
}

data class CacheCategoryStats(
    val category: CacheCategory,
    val bytes: Long = 0L,
    val itemCount: Int = 0,
)

data class CacheStorageSnapshot(
    val loading: Boolean = true,
    val clearing: Boolean = false,
    val audioCache: CacheCategoryStats = CacheCategoryStats(CacheCategory.AUDIO_CACHE),
    val artwork: CacheCategoryStats = CacheCategoryStats(CacheCategory.ARTWORK),
    val lyrics: CacheCategoryStats = CacheCategoryStats(CacheCategory.LYRICS),
    val other: CacheCategoryStats = CacheCategoryStats(CacheCategory.OTHER),
    val freeDeviceBytes: Long = 0L,
) {
    val categories: List<CacheCategoryStats>
        get() = listOf(audioCache, artwork, lyrics, other)

    val totalBytes: Long
        get() = audioCache.bytes + artwork.bytes + lyrics.bytes + other.bytes

    fun bytesFor(selected: Set<CacheCategory>): Long =
        categories.filter { it.category in selected }.sumOf { it.bytes }
}

/**
 * Measures and selectively clears Soneth's real on-disk caches:
 *  - AUDIO_CACHE: Media3 SimpleCache in `cacheDir/audio` (cached streams, never touches offline downloads)
 *  - ARTWORK: Coil 3 disk cache + artist avatar URL cache
 *  - LYRICS: LyricsDiskCache in `filesDir/lyrics`
 *  - OTHER: Remaining service/temporary files in `cacheDir`
 */
internal object CacheStorageManager {
    private val artworkCacheDirNames = setOf("image_cache", "coil3_disk_cache")
    private const val AUDIO_CACHE_DIR_NAME = "audio"
    private const val AUDIO_EXPORTS_DIR_NAME = "audio-exports"
    private const val AVATAR_CACHE_FILE_NAME = "artist-avatar-cache-v1.json"

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun measure(context: Context): CacheStorageSnapshot = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? NeDotifyApp
        val cacheRoot = context.cacheDir
        val audioDir = File(cacheRoot, AUDIO_CACHE_DIR_NAME)

        val (audioBytes, audioCount) = runCatching {
            val simpleCache = app?.audioCache
            if (simpleCache != null) {
                val keys = simpleCache.keys
                val space = simpleCache.cacheSpace.coerceAtLeast(0L)
                val fallbackSize = if (space > 0L) space else directorySize(audioDir)
                fallbackSize to keys.size
            } else {
                directorySize(audioDir) to countFiles(audioDir)
            }
        }.getOrDefault(directorySize(audioDir) to 0)

        val coilDiskDir = resolveCoilDiskDir(context)
        val avatarFile = File(cacheRoot, AVATAR_CACHE_FILE_NAME)
        val artworkBytes = (coilDiskDir?.let(::directorySize) ?: 0L) +
            if (avatarFile.isFile) avatarFile.length().coerceAtLeast(0L) else 0L
        val artworkCount = coilDiskDir?.let(::countArtworkEntries) ?: 0

        val lyricsDir = File(context.filesDir, "lyrics")
        val lyricFiles = lyricsDir.listFiles()?.filter { it.isFile && it.name.endsWith(".json") }.orEmpty()
        val lyricsBytes = lyricFiles.sumOf { it.length().coerceAtLeast(0L) }
        val lyricsCount = lyricFiles.size

        val ignoredNames = buildSet {
            add(AUDIO_CACHE_DIR_NAME)
            add(AUDIO_EXPORTS_DIR_NAME)
            add(AVATAR_CACHE_FILE_NAME)
            addAll(artworkCacheDirNames)
            coilDiskDir?.takeIf { it.parentFile == cacheRoot }?.name?.let(::add)
        }
        val otherEntries = cacheRoot.listFiles()?.filter { it.name !in ignoredNames }.orEmpty()
        val otherBytes = otherEntries.sumOf(::fileOrDirSize)
        val otherCount = otherEntries.sumOf(::countFiles)

        val freeBytes = runCatching { StatFs(cacheRoot.path).availableBytes.coerceAtLeast(0L) }.getOrDefault(0L)

        CacheStorageSnapshot(
            loading = false,
            clearing = false,
            audioCache = CacheCategoryStats(CacheCategory.AUDIO_CACHE, audioBytes, audioCount),
            artwork = CacheCategoryStats(CacheCategory.ARTWORK, artworkBytes, artworkCount),
            lyrics = CacheCategoryStats(CacheCategory.LYRICS, lyricsBytes, lyricsCount),
            other = CacheCategoryStats(CacheCategory.OTHER, otherBytes, otherCount),
            freeDeviceBytes = freeBytes,
        )
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun clear(context: Context, categories: Set<CacheCategory>): Long = withContext(Dispatchers.IO) {
        if (categories.isEmpty()) return@withContext 0L
        val before = measure(context).bytesFor(categories)
        val app = context.applicationContext as? NeDotifyApp
        val cacheRoot = context.cacheDir

        if (CacheCategory.AUDIO_CACHE in categories) {
            runCatching {
                val simpleCache = app?.audioCache
                if (simpleCache != null) {
                    simpleCache.keys.toList().forEach { key ->
                        runCatching { simpleCache.removeResource(key) }
                    }
                } else {
                    File(cacheRoot, AUDIO_CACHE_DIR_NAME).deleteRecursively()
                }
            }
        }

        if (CacheCategory.ARTWORK in categories) {
            runCatching {
                val loader = SingletonImageLoader.get(context)
                loader.diskCache?.clear()
                loader.memoryCache?.clear()
            }
            runCatching { File(cacheRoot, AVATAR_CACHE_FILE_NAME).delete() }
            runCatching { app?.repository?.musicCatalog?.clearArtistAvatarCache() }
        }

        if (CacheCategory.LYRICS in categories) {
            val lyricsDir = File(context.filesDir, "lyrics")
            lyricsDir.listFiles()?.forEach { file ->
                if (file.isFile && (file.name.endsWith(".json") || file.name.endsWith(".tmp"))) {
                    runCatching { file.delete() }
                }
            }
        }

        if (CacheCategory.OTHER in categories) {
            val coilDiskDir = resolveCoilDiskDir(context)
            val protectedNames = buildSet {
                add(AUDIO_CACHE_DIR_NAME)
                add(AUDIO_EXPORTS_DIR_NAME)
                add(AVATAR_CACHE_FILE_NAME)
                addAll(artworkCacheDirNames)
                coilDiskDir?.takeIf { it.parentFile == cacheRoot }?.name?.let(::add)
            }
            cacheRoot.listFiles()?.forEach { entry ->
                if (entry.name !in protectedNames) {
                    runCatching { entry.deleteRecursively() }
                }
            }
        }

        before
    }

    private fun resolveCoilDiskDir(context: Context): File? {
        val fromLoader = runCatching {
            SingletonImageLoader.get(context).diskCache?.directory?.toFile()
        }.getOrNull()
        if (fromLoader != null && fromLoader.exists()) return fromLoader
        return artworkCacheDirNames.firstNotNullOfOrNull { name ->
            File(context.cacheDir, name).takeIf { it.exists() }
        }
    }

    private fun countArtworkEntries(dir: File): Int {
        val files = dir.listFiles()?.filter { it.isFile && it.name != "journal" && !it.name.endsWith(".tmp") }.orEmpty()
        if (files.isEmpty()) return 0
        // Okio DiskLruCache stores metadata (.0) and body (.1) per cached cover.
        val bodies = files.count { it.name.endsWith(".1") }
        return if (bodies > 0) bodies else (files.size + 1) / 2
    }

    private fun fileOrDirSize(entry: File): Long = when {
        entry.isFile -> entry.length().coerceAtLeast(0L)
        entry.isDirectory -> directorySize(entry)
        else -> 0L
    }

    private fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length().coerceAtLeast(0L) }
    }

    private fun countFiles(entry: File): Int {
        if (!entry.exists()) return 0
        if (entry.isFile) return 1
        return entry.walkTopDown().count { it.isFile }
    }
}
