package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.coroutines.coroutineContext

data class CatalogMatch(val track:Track,val confidence:Double)

/** A catalog entry is not audio. Only a separately identified, sufficiently close provider track is playable. */
object CatalogMatcher {
    private val releaseCredit = Regex("(?i)\\s+\\[NCS Release]\\s*$")
    private val bracketedDecoration=Regex("(?i)\\s*[\\[(](?:official(?:\\s+(?:audio|video|music video))?|lyrics?|visuali[sz]er|hd|hq|4k)[\\])]\\s*$")
    private const val VIDEO_SUFFIX = "(?:official\\s+(?:audio|video|music video)|lyric\\s+video|visuali[sz]er)\\s*$"
    private val technicalSuffix=Regex("(?i)(?:\\s*[-|–—]\\s*|\\s+)$VIDEO_SUFFIX")
    private val explicitTechnicalSuffix=Regex("(?i)\\s*[-|–—]\\s*$VIDEO_SUFFIX")
    private val embeddedArtistSeparator = Regex("""\s+[-–—|]\s+|\s*:\s+""")
    private val embeddedArtistCollaborators = Regex("(?i)\\s*(?:,|;|&|\\bfeat\\.?\\s+|\\bft\\.?\\s+)\\s*")
    private val remix = listOf("remix", "ремикс")
    private val versionSuffix = Regex("""\s*(?:\(([^()]+)\)|\[([^\[\]]+)]|\s+[-–—|]\s+([^()\[\]]+))\s*$""")
    private val versions=listOf(remix,listOf("live","концерт","концертн*"),
        listOf("acoustic","акустика","акустическ*"),listOf("instrumental","инструментал","инструментальн*","минус","минусовк*"),
        listOf("karaoke","караоке"),listOf("cover","кавер"),listOf("sped up","speed up","ускоренн*"),
        listOf("slowed","замедленн*"),listOf("remaster","remastered"),listOf("nightcore"),listOf("vip"),
        listOf("bootleg"),listOf("reverb"),listOf("8d"),listOf("bass boosted"),listOf("mashup"),
        listOf("edit"),listOf("acapella","a cappella","acappella"))
    private fun normalize(raw:String):String=Normalizer.normalize(raw,Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё','е')
        .replace(Regex("[^\\p{L}\\p{N}]+")," ").trim().replace(Regex("\\s+")," ")
    private fun withoutDecoration(raw: String, suffix: Regex = technicalSuffix): String {
        var value=raw
        while(true) {
            val next=suffix.replace(bracketedDecoration.replace(value,""),"")
            if(next==value)return value
            value=next
        }
    }
    private fun hasVersion(value: String, tags: List<String>): Boolean = tags.any { tag ->
        if (tag.endsWith('*')) value.split(' ').any { it.startsWith(tag.dropLast(1)) }
        else " $tag " in " $value "
    }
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
        .flatMap { listOf(it) + it.split(", ") }.map(::normalize).filter(String::isNotBlank).distinct()

    private fun tokens(value:String):Set<String> = value.split(' ').filter(String::isNotEmpty).toSet()
    private fun similarity(a:String,b:String):Double {
        if(a.isBlank() || b.isBlank())return 0.0
        if(a==b)return 1.0
        val x=tokens(a);val y=tokens(b)
        if(x.isEmpty() || y.isEmpty())return 0.0
        return (2.0*x.intersect(y).size)/(x.size+y.size)
    }
    private data class CandidateTitle(val normalized: String, val embeddedArtistMatched: Boolean)

    private fun candidateTitles(raw: String, targetTitle: String, artist: List<String>): List<CandidateTitle> {
        val unstripped = normalize(raw)
        val forms = mutableListOf(CandidateTitle(unstripped, embeddedArtistMatched = false))
        val split = embeddedArtistSeparator.split(raw.trim(), limit = 2)
        if (split.size == 2 && split[1].isNotBlank()) {
            val leftNormalized = normalize(split[0])
            val leftCredits = artistNames(split[0].split(embeddedArtistCollaborators))
            if (leftNormalized in artist || leftCredits.firstOrNull() in artist) {
                val rightNormalized = normalize(split[1])
                if (rightNormalized.isNotEmpty()) {
                    forms += CandidateTitle(rightNormalized, embeddedArtistMatched = true)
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
        val undecoratedTitle = withoutDecoration(releaseCredit.replace(metadata.title, ""), explicitTechnicalSuffix)
        val normalizedUndecoratedTitle = normalize(undecoratedTitle)
        val artist = artistNames(metadata.artists).sortedByDescending(String::length)
        return candidates.asSequence().filter {it.source in setOf("soundcloud","youtube") && it.id=="${it.source}:${it.sourceId}"}.mapNotNull {track->
            val rawCandidate = releaseCredit.replace(track.title, "")
            val undecoratedCandidate = withoutDecoration(rawCandidate)
            // YouTube commonly includes the artist in the title; never use the uploader alone as identity.
            val candidateArtists = artistNames(listOf(track.artist))
            val baseAuthor = artist.maxOfOrNull { credit ->
                candidateArtists.maxOfOrNull { similarity(credit, it) } ?: 0.0
            } ?: 0.0
            val knownDuration=metadata.durationMs>0 && track.durationMs>0
            val difference=abs(metadata.durationMs-track.durationMs)
            if(knownDuration && difference>maxOf(8_000L,(metadata.durationMs*.04).toLong()))return@mapNotNull null
            val duration=if(!knownDuration).5 else (1.0-difference.toDouble()/maxOf(8_000L,(metadata.durationMs*.04).toLong())).coerceIn(0.0,1.0)
            fun score(title: String, candidate: CandidateTitle, exactRaw: Boolean): CatalogMatch? {
                if (exactRaw && candidate.normalized != fullTitle) return null
                val author = if (candidate.embeddedArtistMatched) 1.0 else baseAuthor
                val name = similarity(title, candidate.normalized)
                val differentVersion = versions.any { tags -> hasVersion(title, tags) != hasVersion(candidate.normalized, tags) }
                val differentRemix = !exactRaw && hasVersion(title, remix) && title != candidate.normalized &&
                    remixCredit(undecoratedTitle).let { credit -> credit == null || credit != remixCredit(undecoratedCandidate) }
                if (author < .70 || name < .86 || differentVersion || differentRemix) return null
                val confidence = name * .60 + author * .30 + duration * .10
                return if (confidence < .87) null else CatalogMatch(track, confidence)
            }
            candidateTitles(rawCandidate, fullTitle, artist)
                .mapNotNull { score(fullTitle, it, exactRaw = true) }
                .maxByOrNull(CatalogMatch::confidence)
                ?.let { return@mapNotNull it }
            candidateTitles(undecoratedCandidate, normalizedUndecoratedTitle, artist)
                .mapNotNull { score(normalizedUndecoratedTitle, it, exactRaw = false) }
                .maxByOrNull(CatalogMatch::confidence)
        }
    }
    suspend fun resolve(metadata:CatalogTrack,searchers:List<suspend (String)->List<Track>>,
        prepare:suspend (Track)->Unit = {}):Track {
        val query="${metadata.artist} ${metadata.title}".take(200)
        var available=false
        var classified:SourceFailure?=null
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
                        if(error.httpCode in setOf(401,403,429))throw error
                        classified=classified?:error
                    }
                    catch(_:Exception){ /* A different matching candidate can still be playable. */ }
                }
            }
            catch(cancelled:CancellationException){throw cancelled}
            catch(error:SourceFailure){if(error.httpCode in setOf(401,403,429))throw error;classified=classified?:error}
            catch(_:Exception){ /* Try the next explicitly supplied playback provider, never a preview URL. */ }
        }
        // No provider answered at all: the request is blocked, not a missing recording.
        // A provider that answered but has no usable recording is a per-item failure.
        if(!available)throw classified?.let {CatalogImportBlocked(it.message?:"Источники воспроизведения недоступны. Повторите позже",it.httpCode)}
            ?:CatalogImportBlocked("Источники воспроизведения недоступны. Повторите позже")
        throw classified ?: SourceFailure("Не найдено достаточно точное совпадение. Найдите нужную версию вручную")
    }
}
