package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.coroutines.coroutineContext

data class CatalogMatch(val track:Track,val confidence:Double)

/**
 * Single source for alternate-edition tags, shared by catalog matching and
 * search ranking so the two cannot drift apart. A trailing `*` in a tag means
 * "any word starting with this prefix" (used for Russian inflections).
 */
internal object CatalogVersionTags {
    val remix = listOf("remix", "ремикс")
    val live = listOf("live", "концерт", "концертн*")
    val acoustic = listOf("acoustic", "акустика", "акустическ*")
    val instrumental = listOf("instrumental", "инструментал", "инструментальн*", "минус", "минусовк*")
    val karaoke = listOf("karaoke", "караоке")
    val cover = listOf("cover", "covers", "кавер", "кавер*")
    val spedUp = listOf("sped up", "speed up", "spedup", "ускорен*")
    val slowed = listOf("slowed", "замедлен*")
    val nightcore = listOf("nightcore")
    val reverb = listOf("reverb", "реверб", "реверб*")
    val radioEdit = listOf("radio edit", "radio version")
    val extended = listOf("extended", "extended version", "расширен*")
    val tribute = listOf("tribute", "трибьют")
    val parody = listOf("parody", "пароди*")
    val piano = listOf("piano", "пианино", "фортепиан*")
    val guitar = listOf("guitar", "гитар*")
    val eightBit = listOf("8bit", "8 bit", "chiptune")

    /**
     * Editions that should not outrank the original when the query does not ask for them.
     * Used only by search ranking; catalog matching distinguishes editions via [all] below.
     * "remastered" is deliberately absent: it is a decorative suffix, not an alternate edition.
     */
    val penalizedGroups = listOf(remix, cover, spedUp, slowed, nightcore, karaoke, live, acoustic, instrumental, reverb, radioEdit, extended, tribute, parody)

    /** Every alternate-edition group catalog matching distinguishes. */
    val all = listOf(
        remix, live, acoustic, instrumental, karaoke, cover, spedUp, slowed,
        nightcore, listOf("vip"),
        listOf("bootleg"), reverb, listOf("8d"), listOf("bass boosted"), listOf("mashup"),
        listOf("edit"), listOf("acapella", "a cappella", "acappella"),
        radioEdit,
        listOf("demo", "демо"), extended, listOf("lofi", "lo fi"),
        listOf("unplugged"), listOf("rework"),
        tribute, parody, piano, guitar, eightBit,
    )

    fun has(normalized: String, tags: List<String>): Boolean = tags.any { tag ->
        if (tag.endsWith('*')) normalized.split(' ').any { it.startsWith(tag.dropLast(1)) }
        else " $tag " in " $normalized "
    }

    /** True when [normalizedTitle] carries a penalized tag that [normalizedQuery] does not ask for. */
    fun hasUnrequestedPenalized(normalizedTitle: String, normalizedQuery: String): Boolean =
        penalizedGroups.any { tags -> has(normalizedTitle, tags) && !has(normalizedQuery, tags) }
}

/** A catalog entry is not audio. Only a separately identified, sufficiently close provider track is playable. */
object CatalogMatcher {
    private const val EMBEDDED_ARTIST_AUTHOR_SCORE = 0.72
    private val releaseCredit = Regex("(?i)\\s+\\[NCS Release]\\s*$")
    private const val DECORATION = "(?:official(?:\\s+(?:audio|video|music video))?|lyrics?(?:\\s+video)?|visuali[sz]er|hd|hq|4k|explicit|clean|album\\s+version|original\\s+mix)"
    private val bracketedDecoration=Regex("(?i)\\s*[\\[(]$DECORATION(?:[\\s,|/]+$DECORATION)*[\\])]\\s*$")
    private val editionDecorationDash = Regex("(?i)\\s*[-–—|]\\s*(?:explicit|clean|album\\s+version|original\\s+mix)\\s*$")
    private val remasterBracketed = Regex("(?i)\\s*[\\[(](?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?(?:\\s+version)?[\\])]\\s*$")
    private val remasterTrailing = Regex("(?i)(?:\\s*[-–—|]\\s*|\\s+)(?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?(?:\\s+version)?\\s*$")
    private const val VIDEO_SUFFIX = "(?:official\\s+(?:audio|video|music video)|lyric\\s+video|visuali[sz]er)\\s*$"
    private val technicalSuffix=Regex("(?i)(?:\\s*[-|–—]\\s*|\\s+)$VIDEO_SUFFIX")
    private val explicitTechnicalSuffix=Regex("(?i)\\s*[-|–—]\\s*$VIDEO_SUFFIX")
    private const val PROMO_CLAUSE = "(?:available\\s+on|out\\s+now(?:\\s+on)?|stream\\s+on|listen\\s+on|free\\s+(?:download|dl))"
    private val promoSuffix = Regex("(?i)\\s*(?:[/|\\-–—]\\s*$PROMO_CLAUSE\\b.*|[\\[(]\\s*$PROMO_CLAUSE\\b[^()\\[\\]]*[\\])])\\s*$")
    private val embeddedArtistSeparator = Regex("""\s+[-–—|]\s+|\s*:\s+""")
    private val embeddedArtistCollaborators = Regex("(?i)(?:\\s*(?:,|;|&|×|\\bfeat(?:uring)?\\.?\\s+|\\bft\\.?\\s+)\\s*|(?<=\\S)\\s+(?:x|with|/)\\s+(?=\\S)|(?<=[^\\s]{3})/(?=[^\\s]{3}))")
    private val guestCredit = Regex("""(?i)\s*(?:\((?:(?:feat(?:uring)?|ft)\.?|with)\s+([^()]+)\)|\[(?:(?:feat(?:uring)?|ft)\.?|with)\s+([^\[\]]+)])\s*$""")
    private val nonWordChars = Regex("[^\\p{L}\\p{N}]+")
    private val multiSpace = Regex("\\s+")
    private val featAlias = Regex("\\b(?:featuring|ft)\\b")
    private val remix = CatalogVersionTags.remix
    private val versionSuffix = Regex("""\s*(?:\(([^()]+)\)|\[([^\[\]]+)]|\s+[-–—|]\s+([^()\[\]]+))\s*$""")
    private val versions = CatalogVersionTags.all
    private val shortLengthMarkers = listOf(
        "intro", "interlude", "outro", "skit", "snippet", "jingle",
        "интро", "интерлюдия", "аутро", "скит",
    )
    private val longLengthMarkers = listOf(
        "mix", "megamix", "set", "dj set", "live set", "continuous", "compilation", "podcast", "hour",
        "часовой", "микс", "сет", "подкаст", "подборка",
    )
    private val partLabels = setOf(
        "part", "pt", "vol", "volume", "chapter", "episode", "ep", "act", "disc", "cd",
        "часть", "том", "глава",
    )

    internal fun cleanRecordingTitle(raw: String): String =
        withoutDecoration(releaseCredit.replace(raw, "")).trim()
    internal fun cleanMatchingTitle(raw: String): String =
        withoutDecoration(releaseCredit.replace(raw, ""), stripRemaster = true).trim()
    private val artistChannelSuffix = Regex("(?i:\\s+-\\s+topic|\\s+vevo)$|VEVO$")
    internal fun cleanArtistCredit(raw: String): String =
        artistChannelSuffix.replace(raw.trim(), "").trim().ifBlank { raw.trim() }
    private fun normalize(raw:String):String=Normalizer.normalize(raw,Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё','е')
        .replace(nonWordChars," ").trim().replace(multiSpace," ").replace(featAlias,"feat")
    private fun withoutDecoration(raw: String, suffix: Regex = technicalSuffix, stripRemaster: Boolean = false): String {
        fun stripIfNonBlank(input: String, pattern: Regex): String {
            val replaced = pattern.replace(input, "")
            return if (replaced.isBlank() && input.isNotBlank()) input else replaced
        }
        var value = raw
        while (true) {
            val afterPromo = stripIfNonBlank(value, promoSuffix)
            val afterBrackets = stripIfNonBlank(afterPromo, bracketedDecoration)
            val afterRemasterBrackets = if (stripRemaster) stripIfNonBlank(afterBrackets, remasterBracketed) else afterBrackets
            val afterSuffix = stripIfNonBlank(afterRemasterBrackets, suffix)
            val afterEditionDash = stripIfNonBlank(afterSuffix, editionDecorationDash)
            val next = if (stripRemaster) stripIfNonBlank(afterEditionDash, remasterTrailing) else afterEditionDash
            if (next == value) return value
            value = next
        }
    }
    private fun hasVersion(value: String, tags: List<String>): Boolean = CatalogVersionTags.has(value, tags)
    private fun remixCredit(title: String): String? {
        var remaining = title
        while (true) {
            val suffix = versionSuffix.find(remaining) ?: return null
            val credit = suffix.groupValues.drop(1).firstOrNull(String::isNotBlank)?.let(::normalize)
            if (credit != null && hasVersion(credit, remix)) return credit
            remaining = remaining.substring(0, suffix.range.first)
        }
    }
    private fun artistNames(credits: List<String>): List<String> = credits
        .flatMap { listOf(it) + embeddedArtistCollaborators.split(it) }
        .map(::normalize)
        .filter(String::isNotBlank)
        .distinct()

    private fun orderedSequenceIncompatible(a: String, b: String): Boolean {
        val aWords = a.split(' ').filter(String::isNotEmpty)
        val bWords = b.split(' ').filter(String::isNotEmpty)
        val aNums = aWords.filter { token -> token.any(Char::isDigit) }
        val bNums = bWords.filter { token -> token.any(Char::isDigit) }
        if (aNums != bNums) return true
        if (aWords.size == bWords.size && aWords.size >= 2 &&
            aWords.dropLast(1) == bWords.dropLast(1) && aWords.last() != bWords.last()) {
            return true
        }
        val aParts = partValues(aWords)
        val bParts = partValues(bWords)
        if (aParts.isNotEmpty() && bParts.isNotEmpty() && aParts != bParts) return true
        return false
    }

    private fun partValues(words: List<String>): List<Pair<String, String>> = buildList {
        for (index in 0 until words.lastIndex) {
            if (words[index] in partLabels) add(words[index] to words[index + 1])
        }
    }

    private fun withoutVerifiedGuestCredit(title: String, otherArtists: List<String>): String {
        val suffix = guestCredit.find(title) ?: return title
        val credit = suffix.groupValues[1].ifBlank { suffix.groupValues[2] }
        val names = embeddedArtistCollaborators.split(credit).map(::normalize)
        val credited = otherArtists.flatMap { listOf(it) + embeddedArtistCollaborators.split(it) }.map(::normalize).toSet()
        return if (names.all { it.isNotBlank() && it in credited }) title.substring(0, suffix.range.first) else title
    }

    private fun tokens(value:String):Set<String> = value.split(' ').filter(String::isNotEmpty).toSet()
    private fun similarity(a:String,b:String):Double {
        if(a.isBlank() || b.isBlank())return 0.0
        if(a==b)return 1.0
        val x=tokens(a);val y=tokens(b)
        if(x.isEmpty() || y.isEmpty())return 0.0
        return (2.0*x.intersect(y).size)/(x.size+y.size)
    }
    private data class CandidateTitle(val normalized: String, val embeddedArtistMatched: Boolean)

    private fun candidateTitles(
        raw: String,
        targetTitle: String,
        artist: List<String>,
        baseAuthor: Double = 0.0,
        tightDurationMatch: Boolean = false,
    ): List<CandidateTitle> {
        val unstripped = normalize(raw)
        val forms = mutableListOf(CandidateTitle(unstripped, embeddedArtistMatched = false))
        val split = embeddedArtistSeparator.split(raw.trim(), limit = 2)
        if (split.size == 2 && split[1].isNotBlank()) {
            val leftNormalized = normalize(split[0])
            val leftCredits = artistNames(split[0].split(embeddedArtistCollaborators))
            val rightNormalized = normalize(split[1])
            if (leftNormalized in artist || leftCredits.firstOrNull() in artist) {
                if (rightNormalized.isNotEmpty()) {
                    forms += CandidateTitle(rightNormalized, embeddedArtistMatched = true)
                }
            } else if (baseAuthor >= 0.90 && tightDurationMatch && rightNormalized.isNotEmpty() && leftNormalized.isNotEmpty()) {
                val leftWords = leftNormalized.split(' ').filter(String::isNotEmpty)
                val artistWords = artist.flatMap { it.split(' ').filter(String::isNotEmpty) }
                val sharedStrongToken = leftWords.any { token -> token.length >= 3 && token in artistWords }
                val extendsSingleWordArtist = artist.all { it.split(' ').filter(String::isNotEmpty).size <= 1 } && leftWords.size > 1
                val hasDerivativeTag = versions.any { tags -> hasVersion(leftNormalized, tags) }
                if (sharedStrongToken && !extendsSingleWordArtist && !hasDerivativeTag) {
                    forms += CandidateTitle(rightNormalized, embeddedArtistMatched = false)
                }
            }
        }
        val prefix = artist.firstOrNull { unstripped.startsWith("$it ") && !targetTitle.startsWith("$it ") }
        if (prefix != null) {
            val stripped = unstripped.removePrefix("$prefix ")
            if (stripped.isNotEmpty()) {
                forms += CandidateTitle(stripped, embeddedArtistMatched = true)
            }
        }
        return forms.distinct()
    }

    fun match(metadata:CatalogTrack,candidates:List<Track>):CatalogMatch? =
        matches(metadata,candidates).maxByOrNull(CatalogMatch::confidence)

    internal fun rankedMatches(metadata:CatalogTrack,candidates:List<Track>):List<Track> =
        matches(metadata,candidates).sortedByDescending(CatalogMatch::confidence).map(CatalogMatch::track).toList()

    private fun matches(metadata:CatalogTrack,candidates:List<Track>):Sequence<CatalogMatch> {
        val fullTitle = normalize(releaseCredit.replace(metadata.title, ""))
        val undecoratedTitle = withoutDecoration(releaseCredit.replace(metadata.title, ""), explicitTechnicalSuffix, stripRemaster = true)
        val normalizedUndecoratedTitle = normalize(undecoratedTitle)
        val artist = artistNames(if (metadata.provider == "youtube") metadata.artists.map(::cleanArtistCredit)
            else metadata.artists).sortedByDescending(String::length)
        return candidates.asSequence().filter {it.source in setOf("soundcloud","youtube","lmusic") && it.id=="${it.source}:${it.sourceId}"}.mapNotNull {track->
            val rawCandidate = releaseCredit.replace(track.title, "")
            val undecoratedCandidate = withoutDecoration(rawCandidate, stripRemaster = true)
            // YouTube commonly includes the artist in the title; never use the uploader alone as identity.
            val candidateArtistRaw = if (track.source == "youtube") cleanArtistCredit(track.artist) else track.artist
            val candidateArtistNormalized = normalize(candidateArtistRaw)
            val candidateArtists = artistNames(listOf(candidateArtistRaw))
            val baseAuthor = artist.maxOfOrNull { credit ->
                candidateArtists.maxOfOrNull { similarity(credit, it) } ?: 0.0
            } ?: 0.0
            val knownDuration = metadata.durationMs > 0 && track.durationMs > 0
            val duration = if (knownDuration) {
                val lowerAllowance = maxOf(5_000L, metadata.durationMs / 20)
                val upperAllowance = maxOf(8_000L, (metadata.durationMs * .04).toLong())
                if (track.durationMs < metadata.durationMs - lowerAllowance ||
                    track.durationMs > metadata.durationMs + upperAllowance) {
                    return@mapNotNull null
                }
                val difference = abs(metadata.durationMs - track.durationMs)
                val allowance = if (track.durationMs < metadata.durationMs) lowerAllowance else upperAllowance
                (1.0 - difference.toDouble() / allowance).coerceIn(0.0, 1.0)
            } else {
                if (metadata.durationMs <= 0 && track.durationMs > 0) {
                    if (track.durationMs < 60_000L && !hasVersion(normalizedUndecoratedTitle, shortLengthMarkers)) {
                        return@mapNotNull null
                    }
                    if (track.durationMs > 720_000L && !hasVersion(normalizedUndecoratedTitle, longLengthMarkers)) {
                        return@mapNotNull null
                    }
                }
                0.5
            }
            fun score(title: String, candidate: CandidateTitle, exactRaw: Boolean): CatalogMatch? {
                if (exactRaw && candidate.normalized != fullTitle) return null
                val targetContext = "$title ${artist.joinToString(" ")}"
                val uploaderDerivative = versions.any { tags ->
                    hasVersion(candidateArtistNormalized, tags) && !hasVersion(targetContext, tags)
                }
                if (uploaderDerivative) return null
                // A channel attributed to a different Topic/VEVO artist is
                // conflicting credit evidence even if it embeds our artist's
                // name in a title.
                if (track.source == "youtube" && candidate.embeddedArtistMatched &&
                    cleanArtistCredit(track.artist) != track.artist.trim() && baseAuthor < .70) return null
                val author = if (candidate.embeddedArtistMatched) maxOf(baseAuthor, EMBEDDED_ARTIST_AUTHOR_SCORE) else baseAuthor
                val name = similarity(title, candidate.normalized)
                val differentVersion = versions.any { tags -> hasVersion(title, tags) != hasVersion(candidate.normalized, tags) }
                val differentRemix = !exactRaw && hasVersion(title, remix) && title != candidate.normalized &&
                    remixCredit(undecoratedTitle).let { credit -> credit == null || credit != remixCredit(undecoratedCandidate) }
                val differentSequence = !exactRaw && orderedSequenceIncompatible(title, candidate.normalized)
                if (author < .70 || name < .86 || differentVersion || differentRemix || differentSequence) return null
                val confidence = name * .60 + author * .30 + duration * .10
                return if (confidence < .87) null else CatalogMatch(track, confidence)
            }
            val tightDurationMatch = knownDuration &&
                abs(metadata.durationMs - track.durationMs) <= maxOf(2_000L, metadata.durationMs / 50)
            candidateTitles(rawCandidate, fullTitle, artist)
                .mapNotNull { score(fullTitle, it, exactRaw = true) }
                .maxByOrNull(CatalogMatch::confidence)
                ?.let { return@mapNotNull it }
            candidateTitles(undecoratedCandidate, normalizedUndecoratedTitle, artist, baseAuthor, tightDurationMatch)
                .mapNotNull { score(normalizedUndecoratedTitle, it, exactRaw = false) }
                .maxByOrNull(CatalogMatch::confidence)
                ?.let { return@mapNotNull it }
            val baseTitle = normalize(withoutVerifiedGuestCredit(undecoratedTitle, listOf(track.artist)))
            val baseCandidate = withoutVerifiedGuestCredit(undecoratedCandidate, metadata.artists)
            if (baseTitle == normalizedUndecoratedTitle && baseCandidate == undecoratedCandidate) return@mapNotNull null
            candidateTitles(baseCandidate, baseTitle, artist, baseAuthor, tightDurationMatch)
                .mapNotNull { score(baseTitle, it, exactRaw = false) }
                .maxByOrNull(CatalogMatch::confidence)
        }
    }
    suspend fun resolve(metadata:CatalogTrack,searchers:List<suspend (String)->List<Track>>,
        prepare:suspend (Track)->Unit = {}):Track {
        val cleanTitle = cleanMatchingTitle(metadata.title).ifBlank { metadata.title }
        val query = "${metadata.artist} $cleanTitle".take(200)
        var available=false
        var classified:SourceFailure?=null
        var blocked:SourceFailure?=null
        for(search in searchers) {
            coroutineContext.ensureActive()
            try {
                val candidates=search(query).toMutableList();available=true
                while(candidates.isNotEmpty()) {
                    val matched=match(metadata,candidates)?:break
                    candidates.removeAll {it.id==matched.track.id}
                    try {
                        prepare(matched.track)
                        return matched.track.copy(title=metadata.title,artist=metadata.artist,album=metadata.album,
                            durationMs=metadata.durationMs.takeIf {it>0}?:matched.track.durationMs,
                            coverUrl=metadata.coverUrl.ifBlank {matched.track.coverUrl})
                    } catch(cancelled:CancellationException){throw cancelled}
                    catch(error:SourceFailure) {
                        if(error.httpCode==429 && blocked==null)blocked=error
                        if(classified==null)classified=error
                        if(error.httpCode==429)break
                    }
                    catch(_:Exception){ /* A different matching candidate can still be playable. */ }
                }
            }
            catch(cancelled:CancellationException){throw cancelled}
            catch(error:SourceFailure) {
                if(error.httpCode in setOf(401,403,429) && blocked==null)blocked=error
                if(classified==null)classified=error
            }
            catch(_:Exception){ /* Try the next explicitly supplied playback provider, never a preview URL. */ }
        }
        // No provider answered at all, or at least one provider was blocked/rate-limited
        // while no alternative succeeded: pause/report blockage instead of marking missing.
        if(!available || blocked!=null) {
            val failure = blocked ?: classified
            throw failure?.let {
                CatalogImportBlocked(it.message ?: "Источники воспроизведения недоступны. Повторите позже", it.httpCode)
            } ?: CatalogImportBlocked("Источники воспроизведения недоступны. Повторите позже")
        }
        val failure = classified
        if (failure != null && failure.httpCode in setOf(401, 403)) {
            throw SourceFailure(failure.message.orEmpty()).also { it.initCause(failure) }
        }
        throw failure ?: SourceFailure("Не найдено достаточно точное совпадение. Найдите нужную версию вручную")
    }
}
