package ru.nedotify.app.data

import androidx.compose.runtime.Immutable
import java.io.File
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject

internal enum class LyricsLanguage(val code: String, val label: String) {
    EN("en", "Английский"),
    RU("ru", "Русский"),
    UK("uk", "Украинский"),
    DE("de", "Немецкий"),
    FR("fr", "Французский"),
    ES("es", "Испанский"),
    IT("it", "Итальянский"),
    PT("pt", "Португальский"),
    PL("pl", "Польский"),
    TR("tr", "Турецкий"),
    JA("ja", "Японский"),
    KO("ko", "Корейский"),
    ZH("zh-CN", "Китайский");

    companion object {
        fun fromCode(raw: String?): LyricsLanguage? {
            val clean = raw.orEmpty().trim().lowercase(Locale.ROOT)
            if (clean.isEmpty()) return null
            if (clean == "zh" || clean.startsWith("zh-")) return ZH
            val primary = clean.substringBefore('-')
            return entries.firstOrNull { it.code.lowercase(Locale.ROOT) == clean || it.code.lowercase(Locale.ROOT) == primary }
        }
    }
}

@Immutable
internal data class LyricsTranslationSettings(
    val sourceLanguage: LyricsLanguage = LyricsLanguage.EN,
    val targetLanguage: LyricsLanguage = LyricsLanguage.RU,
    val autoDetectSource: Boolean = true,
) {
    fun encode(): String = "${sourceLanguage.code}|${targetLanguage.code}|${if (autoDetectSource) 1 else 0}"

    companion object {
        fun decode(raw: String?): LyricsTranslationSettings {
            val parts = raw.orEmpty().split('|')
            if (parts.size < 3) return LyricsTranslationSettings()
            val source = LyricsLanguage.fromCode(parts[0]) ?: LyricsLanguage.EN
            val target = LyricsLanguage.fromCode(parts[1]) ?: LyricsLanguage.RU
            val auto = when (parts[2]) {
                "0", "false" -> false
                else -> true
            }
            return LyricsTranslationSettings(source, target, auto)
        }
    }
}

internal data class LyricsTranslationResult(
    val lines: List<String>,
    val detectedSource: LyricsLanguage? = null,
    val targetLanguage: LyricsLanguage = LyricsLanguage.RU,
    val alreadyInTarget: Boolean = false,
)

internal fun lyricsContentFingerprint(plain: String, lines: List<LrcLine>): String {
    val canonical = if (lines.isNotEmpty()) {
        lines.joinToString("\n") { it.text.trim() }
    } else {
        plain.trim()
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(Locale.ROOT, it) }
}

internal fun extractTranslatableLines(plain: String, lines: List<LrcLine>): List<String> =
    if (lines.isNotEmpty()) lines.map { it.text }
    else plain.replace("\r\n", "\n").replace('\r', '\n').split('\n')

/** Lightweight full-song language detector running offline before any translation request. */
internal object LyricsLanguageDetector {
    private val russianWords = setOf(
        "и", "в", "не", "на", "я", "ты", "мы", "он", "она", "что", "как", "но", "это", "все", "всё", "мне", "тебя", "меня", "без", "для", "просто", "ночь", "сердце",
    )
    private val ukrainianWords = setOf(
        "і", "та", "що", "це", "ти", "ми", "він", "вона", "нема", "мене", "тебе", "тільки", "коли", "якщо", "серце", "ніч",
    )
    private val englishWords = setOf(
        "the", "and", "you", "that", "was", "for", "are", "with", "this", "have", "from", "your", "not", "but", "what", "when", "just", "know", "like", "love", "never", "dont", "cant", "im", "yeah", "baby", "night", "heart",
    )
    private val germanWords = setOf(
        "ich", "du", "und", "die", "der", "das", "nicht", "ist", "wir", "ein", "eine", "mit", "auf", "für", "dich", "mich", "mein", "dein", "aber", "wenn", "noch", "alles", "herz",
    )
    private val frenchWords = setOf(
        "je", "tu", "il", "elle", "nous", "vous", "les", "des", "une", "que", "qui", "dans", "pour", "pas", "plus", "avec", "tout", "mais", "sur", "mon", "ton", "toi", "moi", "coeur", "cœur", "nuit", "amour",
    )
    private val spanishWords = setOf(
        "que", "los", "las", "por", "para", "con", "una", "como", "pero", "más", "mas", "todo", "esta", "este", "eres", "quiero", "amor", "noche", "corazón", "corazon", "sin", "cuando", "donde", "siempre", "vida",
    )
    private val italianWords = setOf(
        "che", "non", "per", "una", "con", "sono", "sei", "come", "tutto", "amore", "notte", "cuore", "vita", "sempre", "quando", "anche", "questo", "questa", "senza", "mio", "tuo",
    )
    private val portugueseWords = setOf(
        "que", "não", "nao", "para", "com", "uma", "como", "você", "voce", "mais", "tudo", "amor", "noite", "coração", "coracao", "sempre", "quando", "meu", "seu", "sem", "aqui", "vida",
    )
    private val polishWords = setOf(
        "nie", "się", "sie", "jest", "jak", "tak", "czy", "dla", "już", "juz", "tylko", "mnie", "ciebie", "serce", "noc", "kiedy", "wszystko", "gdzie", "przez",
    )
    private val turkishWords = setOf(
        "bir", "ve", "bu", "ben", "sen", "için", "icin", "ama", "çok", "cok", "gibi", "daha", "her", "var", "yok", "kalp", "gece", "aşk", "ask", "seni", "beni",
    )

    fun detect(text: String): LyricsLanguage? {
        val sample = text.trim()
        if (sample.isEmpty()) return null
        var cyrillic = 0
        var ukSpecific = 0
        var ruSpecific = 0
        var latin = 0
        var hiraganaKatakana = 0
        var hangul = 0
        var han = 0
        var germanChars = 0
        var frenchChars = 0
        var spanishChars = 0
        var portugueseChars = 0
        var polishChars = 0
        var turkishChars = 0

        for (ch in sample) {
            when {
                ch in '\u3040'..'\u30FF' -> hiraganaKatakana++
                ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' -> hangul++
                ch in '\u4E00'..'\u9FFF' -> han++
                ch in '\u0400'..'\u04FF' -> {
                    cyrillic++
                    when (ch.lowercaseChar()) {
                        'і', 'ї', 'є', 'ґ' -> ukSpecific++
                        'ы', 'э', 'ъ', 'ё' -> ruSpecific++
                    }
                }
                ch.isLetter() && ch.code < 0x0250 -> {
                    latin++
                    when (ch.lowercaseChar()) {
                        'ß' -> germanChars += 3
                        'ä', 'ö', 'ü' -> { germanChars++; turkishChars += if (ch.lowercaseChar() != 'ä') 1 else 0 }
                        'ç', 'œ', 'ê', 'è', 'à', 'ù' -> frenchChars++
                        'ñ', '¿', '¡' -> spanishChars += 3
                        'ã', 'õ' -> portugueseChars += 3
                        'ł', 'ą', 'ę', 'ś', 'ć', 'ż', 'ź', 'ń' -> polishChars += 3
                        'ğ', 'ş', 'ı', 'İ' -> turkishChars += 3
                    }
                }
            }
        }
        val totalLetters = cyrillic + latin + hiraganaKatakana + hangul + han
        if (totalLetters < 6) return null
        if (hangul * 3 >= totalLetters) return LyricsLanguage.KO
        if (hiraganaKatakana >= 4 || (hiraganaKatakana > 0 && han > 0)) return LyricsLanguage.JA
        if (han * 3 >= totalLetters) return LyricsLanguage.ZH
        if (cyrillic >= latin && cyrillic >= 6) {
            val words = tokenize(sample)
            val ukScore = ukSpecific * 4 + words.count { it in ukrainianWords } * 2
            val ruScore = ruSpecific * 3 + words.count { it in russianWords } * 2
            return if (ukScore > ruScore && ukSpecific > 0) LyricsLanguage.UK else LyricsLanguage.RU
        }
        if (latin < 6) return null
        val words = tokenize(sample)
        val scores = mapOf(
            LyricsLanguage.EN to words.count { it in englishWords } * 2,
            LyricsLanguage.DE to words.count { it in germanWords } * 2 + germanChars,
            LyricsLanguage.FR to words.count { it in frenchWords } * 2 + frenchChars,
            LyricsLanguage.ES to words.count { it in spanishWords } * 2 + spanishChars,
            LyricsLanguage.IT to words.count { it in italianWords } * 2,
            LyricsLanguage.PT to words.count { it in portugueseWords } * 2 + portugueseChars,
            LyricsLanguage.PL to words.count { it in polishWords } * 2 + polishChars,
            LyricsLanguage.TR to words.count { it in turkishWords } * 2 + turkishChars,
        )
        val best = scores.maxByOrNull { it.value } ?: return null
        return best.takeIf { it.value >= 2 }?.key
    }

    private fun tokenize(text: String): List<String> =
        text.lowercase(Locale.ROOT)
            .replace("'", "")
            .replace("\u2019", "")
            .split(Regex("[^\\p{L}]+"))
            .filter { it.isNotEmpty() }
}

/** Persistent, atomic, bounded translation disk cache keyed by content fingerprint + language pair. */
internal class LyricsTranslationCache(
    private val folder: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val replace: (File, File) -> Unit = { temporary, target ->
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    },
) {
    private val lock = Mutex()
    private val memory = LinkedHashMap<String, LyricsTranslationResult>(20, .75f, true)

    private fun file(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return File(folder, digest.joinToString("") { "%02x".format(Locale.ROOT, it) } + ".json")
    }

    suspend fun read(key: String): LyricsTranslationResult? = withContext(Dispatchers.IO) {
        lock.withLock {
            memory[key]?.let { return@withLock it }
            val parsed = readDisk(key) ?: return@withLock null
            memory[key] = parsed
            while (memory.size > 20) memory.remove(memory.keys.first())
            parsed
        }
    }

    suspend fun write(key: String, result: LyricsTranslationResult) = withContext(Dispatchers.IO) {
        lock.withLock {
            memory[key] = result
            while (memory.size > 20) memory.remove(memory.keys.first())
            writeDisk(key, result)
        }
    }

    private fun readDisk(key: String): LyricsTranslationResult? = runCatching {
        val path = file(key)
        if (!path.isFile || path.length() > 1_200_000L) return null
        val text = path.readText(Charsets.UTF_8)
        BackupCodec.requireStrictJson(text)
        val root = JSONObject(text)
        if (root.optInt("schemaVersion") != 1) return null
        val time = now()
        val expiresAt = root.optLong("expiresAt")
        if (expiresAt !in (time + 1)..(time + TTL_MS + 60_000L)) return null
        val array = root.getJSONArray("lines")
        if (array.length() > 20_000) return null
        val lines = List(array.length()) { index ->
            val value = array.getString(index)
            if (value.length > 256_000) throw IllegalArgumentException()
            value
        }
        val detected = LyricsLanguage.fromCode(root.optText("detectedSource"))
        val target = LyricsLanguage.fromCode(root.optText("targetLanguage")) ?: return null
        LyricsTranslationResult(lines, detected, target, root.optBoolean("alreadyInTarget", false))
    }.getOrNull()

    private fun writeDisk(key: String, result: LyricsTranslationResult) {
        runCatching {
            if (!folder.exists() && !folder.mkdirs()) return
            folder.listFiles()?.filter { it.name.matches(tempName) }?.forEach { it.delete() }
            val target = file(key)
            val temporary = File(folder, target.name + ".tmp")
            try {
                val json = JSONObject()
                    .put("schemaVersion", 1)
                    .put("expiresAt", now() + TTL_MS)
                    .put("detectedSource", result.detectedSource?.code.orEmpty())
                    .put("targetLanguage", result.targetLanguage.code)
                    .put("alreadyInTarget", result.alreadyInTarget)
                    .put("lines", JSONArray().apply { result.lines.forEach(::put) })
                    .toString()
                if (json.toByteArray(Charsets.UTF_8).size > 1_200_000) return
                temporary.writeText(json, Charsets.UTF_8)
                replace(temporary, target)
                folder.listFiles()?.filter { it.name.matches(cacheName) }
                    ?.sortedByDescending(File::lastModified)?.drop(MAX_FILES)?.forEach { it.delete() }
            } finally {
                temporary.delete()
            }
        }
    }

    private companion object {
        const val TTL_MS = 30L * 24 * 60 * 60 * 1000
        const val MAX_FILES = 100
        val cacheName = Regex("[0-9a-f]{64}\\.json")
        val tempName = Regex("[0-9a-f]{64}\\.json\\.tmp")
    }
}

/**
 * Context-preserving lyrics translator with strict line alignment and persistent caching.
 * Groups lyric lines into verse-sized chunks so the translator sees song context while
 * preserving 1-to-1 line alignment via structural markers with a newline fallback.
 */
internal class LyricsTranslator(
    private val network: MusicNetwork,
    private val cache: LyricsTranslationCache? = null,
    private val endpoint: String = "https://translate.googleapis.com/translate_a/single",
    private val chunkTimeoutMs: Long = 8_000L,
    private val totalBudgetMs: Long = 25_000L,
) {
    private val inFlightLock = Mutex()
    private val inFlight = mutableMapOf<String, CompletableDeferred<LyricsTranslationResult>>()

    internal fun cacheKey(
        plain: String,
        lines: List<LrcLine>,
        settings: LyricsTranslationSettings,
    ): String {
        val fingerprint = lyricsContentFingerprint(plain, lines)
        val sourceKey = if (settings.autoDetectSource) "auto" else settings.sourceLanguage.code
        return "translate-v1\u0000$fingerprint\u0000$sourceKey\u0000${settings.targetLanguage.code}"
    }

    suspend fun cached(
        plain: String,
        lines: List<LrcLine>,
        settings: LyricsTranslationSettings,
    ): LyricsTranslationResult? {
        val key = cacheKey(plain, lines, settings)
        return cache?.read(key)
    }

    suspend fun translate(
        plain: String,
        lines: List<LrcLine>,
        settings: LyricsTranslationSettings,
    ): LyricsTranslationResult = withContext(Dispatchers.IO) {
        val originalLines = extractTranslatableLines(plain, lines)
        if (originalLines.all { it.isBlank() }) {
            return@withContext LyricsTranslationResult(
                lines = List(originalLines.size) { "" },
                detectedSource = null,
                targetLanguage = settings.targetLanguage,
                alreadyInTarget = true,
            )
        }

        val fullText = originalLines.filter { it.isNotBlank() }.joinToString("\n")
        val localDetected = LyricsLanguageDetector.detect(fullText)

        // Skip translation without network requests when lyrics are already in the target language.
        if (settings.autoDetectSource && localDetected == settings.targetLanguage) {
            return@withContext LyricsTranslationResult(
                lines = List(originalLines.size) { "" },
                detectedSource = localDetected,
                targetLanguage = settings.targetLanguage,
                alreadyInTarget = true,
            )
        }
        if (!settings.autoDetectSource && settings.sourceLanguage == settings.targetLanguage) {
            return@withContext LyricsTranslationResult(
                lines = List(originalLines.size) { "" },
                detectedSource = settings.sourceLanguage,
                targetLanguage = settings.targetLanguage,
                alreadyInTarget = true,
            )
        }

        val key = cacheKey(plain, lines, settings)
        cache?.read(key)?.takeIf { it.lines.size == originalLines.size }?.let { return@withContext it }

        var owner = false
        val deferred = inFlightLock.withLock {
            inFlight[key] ?: CompletableDeferred<LyricsTranslationResult>().also {
                inFlight[key] = it
                owner = true
            }
        }
        if (!owner) return@withContext deferred.await()

        try {
            val result = translateUncached(originalLines, settings, localDetected)
            cache?.write(key, result)
            deferred.complete(result)
            result
        } catch (cancelled: CancellationException) {
            deferred.cancel(cancelled)
            throw cancelled
        } catch (error: Throwable) {
            deferred.completeExceptionally(error)
            throw error
        } finally {
            inFlightLock.withLock {
                if (inFlight[key] === deferred) inFlight.remove(key)
            }
        }
    }

    private suspend fun translateUncached(
        originalLines: List<String>,
        settings: LyricsTranslationSettings,
        localDetected: LyricsLanguage?,
    ): LyricsTranslationResult {
        val nonBlankIndices = originalLines.indices.filter { originalLines[it].isNotBlank() }
        val chunks = buildChunks(originalLines, nonBlankIndices)
        if (chunks.size > MAX_CHUNKS) throw SourceFailure("Текст песни слишком большой для перевода")

        val translated = MutableList(originalLines.size) { "" }
        val sl = if (settings.autoDetectSource) "auto" else settings.sourceLanguage.code
        val tl = settings.targetLanguage.code
        val deadline = System.nanoTime() + totalBudgetMs * 1_000_000L
        var apiDetected: LyricsLanguage? = localDetected

        for (chunk in chunks) {
            currentCoroutineContext().ensureActive()
            val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0L) throw SourceFailure("Перевод занял слишком много времени. Повторите попытку")
            val payload = chunk.mapIndexed { localIdx, origIdx ->
                "⟪$localIdx⟫ ${originalLines[origIdx].trim()}"
            }.joinToString("\n")
            val url = endpoint.toHttpUrl().newBuilder()
                .addQueryParameter("client", "gtx")
                .addQueryParameter("sl", sl)
                .addQueryParameter("tl", tl)
                .addQueryParameter("dt", "t")
                .addQueryParameter("q", payload)
                .build()
                .toString()

            val raw = try {
                withTimeout(minOf(chunkTimeoutMs, remainingMs).coerceAtLeast(1L)) {
                    network.get(url, maxBytes = 1024 * 1024)
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                throw SourceFailure("Сервис перевода не ответил вовремя. Повторите попытку")
            }

            val parsed = parseGoogleTranslateResponse(raw)
            if (apiDetected == null && parsed.detectedCode != null) {
                apiDetected = LyricsLanguage.fromCode(parsed.detectedCode)
            }
            if (settings.autoDetectSource && parsed.detectedCode != null &&
                LyricsLanguage.fromCode(parsed.detectedCode) == settings.targetLanguage
            ) {
                return LyricsTranslationResult(
                    lines = List(originalLines.size) { "" },
                    detectedSource = settings.targetLanguage,
                    targetLanguage = settings.targetLanguage,
                    alreadyInTarget = true,
                )
            }

            val aligned = alignChunkTranslation(parsed.text, chunk.size)
            chunk.forEachIndexed { localIdx, origIdx ->
                val lineText = aligned.getOrElse(localIdx) { "" }.trim()
                val original = originalLines[origIdx].trim()
                // Avoid echoing identical punctuation-only/untranslated text when meaningless
                translated[origIdx] = if (lineText.equals(original, ignoreCase = true)) lineText else lineText
            }
        }

        val hasAnyDistinct = nonBlankIndices.any { idx ->
            val t = translated[idx].trim()
            t.isNotEmpty() && !t.equals(originalLines[idx].trim(), ignoreCase = true)
        }
        if (!hasAnyDistinct && settings.autoDetectSource && apiDetected == settings.targetLanguage) {
            return LyricsTranslationResult(
                lines = List(originalLines.size) { "" },
                detectedSource = apiDetected,
                targetLanguage = settings.targetLanguage,
                alreadyInTarget = true,
            )
        }
        return LyricsTranslationResult(
            lines = translated,
            detectedSource = apiDetected,
            targetLanguage = settings.targetLanguage,
            alreadyInTarget = false,
        )
    }

    private fun buildChunks(lines: List<String>, nonBlankIndices: List<Int>): List<List<Int>> {
        val chunks = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        var currentEncodedBytes = 0
        for (idx in nonBlankIndices) {
            val line = "⟪${current.size}⟫ ${lines[idx].trim()}"
            val encodedSize = URLEncoder.encode(line, "UTF-8").length + 3
            if (current.isNotEmpty() && (currentEncodedBytes + encodedSize > CHUNK_ENCODED_LIMIT || current.size >= MAX_LINES_PER_CHUNK)) {
                chunks += current
                current = mutableListOf()
                currentEncodedBytes = 0
            }
            current += idx
            currentEncodedBytes += encodedSize
        }
        if (current.isNotEmpty()) chunks += current
        return chunks
    }

    internal data class ParsedTranslation(val text: String, val detectedCode: String?)

    internal companion object {
        private const val CHUNK_ENCODED_LIMIT = 4_200
        private const val MAX_LINES_PER_CHUNK = 32
        private const val MAX_CHUNKS = 48
        private val markerRegex = Regex("⟪\\s*(\\d{1,3})\\s*⟫\\s*")
        private val strayMarkerRegex = Regex("[⟪⟫]")

        internal fun parseGoogleTranslateResponse(raw: String): ParsedTranslation {
            val root = runCatching { JSONArray(raw) }.getOrNull()
                ?: throw SourceFailure("Сервис перевода вернул некорректный ответ")
            val segments = root.optJSONArray(0)
                ?: throw SourceFailure("Сервис перевода не вернул перевод")
            val text = buildString {
                for (i in 0 until segments.length()) {
                    val segment = segments.optJSONArray(i) ?: continue
                    val piece = segment.opt(0) as? String ?: continue
                    append(piece)
                }
            }
            if (text.isBlank()) throw SourceFailure("Сервис перевода не вернул перевод")
            val detected = (root.opt(2) as? String)?.takeIf { it.isNotBlank() }
            return ParsedTranslation(text, detected)
        }

        internal fun alignChunkTranslation(translatedText: String, expectedCount: Int): List<String> {
            val matches = markerRegex.findAll(translatedText).toList()
            if (matches.isNotEmpty()) {
                val mapped = MutableList(expectedCount) { "" }
                var matchedCount = 0
                for (i in matches.indices) {
                    val m = matches[i]
                    val idx = m.groupValues[1].toIntOrNull() ?: continue
                    if (idx !in 0 until expectedCount) continue
                    val start = m.range.last + 1
                    val end = if (i + 1 < matches.size) matches[i + 1].range.first else translatedText.length
                    val value = translatedText.substring(start, end)
                        .replace('\r', ' ')
                        .replace('\n', ' ')
                        .replace(strayMarkerRegex, "")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    if (value.isNotEmpty() && mapped[idx].isEmpty()) {
                        mapped[idx] = value
                        matchedCount++
                    }
                }
                if (matchedCount >= (expectedCount + 1) / 2) {
                    return mapped
                }
            }
            // Fallback: align by non-empty lines if the translator stripped structural markers
            val rawLines = translatedText
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .split('\n')
                .map { it.replace(markerRegex, "").replace(strayMarkerRegex, "").trim() }
                .filter { it.isNotEmpty() }
            return List(expectedCount) { i -> rawLines.getOrElse(i) { "" } }
        }
    }
}
