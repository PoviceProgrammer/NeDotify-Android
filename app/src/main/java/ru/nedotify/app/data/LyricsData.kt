package ru.nedotify.app.data

import org.json.JSONObject

data class LyricWord(val timeMs:Long,val endTimeMs:Long=-1L,val text:String)
data class LrcLine(val timeMs:Long,val text:String,val endTimeMs:Long=-1L,val words:List<LyricWord> = emptyList())
data class LyricsResult(
    val plain: String = "",
    val lines: List<LrcLine> = emptyList(),
    val instrumental: Boolean = false,
    val source: String = "",
    val manual: Boolean = false,
)

private const val MAX_LYRICS_CHARS = 256_000
private const val MAX_LYRICS_LINES = 20_000
private const val MAX_LYRICS_WORDS = 200_000
private const val MAX_LYRICS_TIME_MS = 604_800_000L

private fun parseTimestampMatch(match:MatchResult):Long? {
    val minutes=match.groupValues[1].toLongOrNull() ?: return null
    val seconds=match.groupValues[2].toIntOrNull() ?: return null
    if(seconds !in 0..59 || minutes !in 0 until 10_080)return null
    val millis=match.groupValues[3].padEnd(3,'0').toLongOrNull() ?: return null
    return minutes*60_000+seconds*1000+millis
}

/**
 * Bounded LRCLIB / Enhanced-LRC parser.
 * Standard `[mm:ss.xx]` lines emit `words = emptyList()`, `endTimeMs = -1L`.
 * Enhanced LRC `<mm:ss.xx>` markers within a line retain genuine per-word timestamps
 * without inventing durations when an explicit end boundary is absent.
 */
fun parseLrc(text:String):List<LrcLine> {
    require(text.length<=MAX_LYRICS_CHARS) {"Текст песни слишком большой"}
    val pattern=Regex("\\[(\\d{1,9}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    val wordPattern=Regex("<(\\d{1,9}):(\\d{2})(?:[.:](\\d{1,3}))?>")
    val offsetPattern=Regex("\\[offset:\\s*([+-]?\\d+)\\s*]",RegexOption.IGNORE_CASE)
    var offset=0L
    var totalWords=0
    val lines=ArrayList<LrcLine>()
    text.lineSequence().forEach {line->
        offsetPattern.matchEntire(line.trim())?.let { tag ->
            tag.groupValues[1].toLongOrNull()?.takeIf {it in -MAX_LYRICS_TIME_MS..MAX_LYRICS_TIME_MS}?.let {offset=it}
            return@forEach
        }
        val lineMatches=pattern.findAll(line).toList()
        if(lineMatches.isEmpty())return@forEach
        val rawContent=line.replace(pattern,"")
        val lyric=rawContent.replace(wordPattern,"").trim()
        val lineTimes=lineMatches.mapNotNull(::parseTimestampMatch)
        if(lineTimes.isEmpty())return@forEach
        val markers=if(lineTimes.size==1)wordPattern.findAll(rawContent).toList() else emptyList()
        val parsedWords=if(markers.isNotEmpty() && rawContent.substring(0,markers.first().range.first).isBlank()) {
            parseEnhancedWords(rawContent,markers,lineTimes.first())
        } else null
        if(parsedWords!=null && parsedWords.first.isNotEmpty()) {
            val (words,endTime)=parsedWords
            totalWords+=words.size
            require(totalWords<=MAX_LYRICS_WORDS) {"В тексте слишком много слов"}
            val wordText=words.joinToString("") {it.text}.trim()
            lines+=LrcLine(lineTimes.first(),wordText.ifBlank {lyric},endTime,words)
            require(lines.size<=MAX_LYRICS_LINES) {"В тексте слишком много строк"}
        } else {
            lineTimes.forEach {time->
                lines+=LrcLine(time,lyric)
                require(lines.size<=MAX_LYRICS_LINES) {"В тексте слишком много строк"}
            }
        }
    }
    val ordered=lines.sortedBy {it.timeMs}
    // Match the desktop parser: a positive embedded offset advances the lyrics.
    return ordered.map {line->
        fun shift(ms:Long)=(ms-offset).coerceIn(0L,MAX_LYRICS_TIME_MS)
        if(line.words.isEmpty() && line.endTimeMs<0L)line.copy(timeMs=shift(line.timeMs))
        else line.copy(
            timeMs=shift(line.timeMs),
            endTimeMs=if(line.endTimeMs>=0L)shift(line.endTimeMs) else -1L,
            words=line.words.map {word->
                word.copy(
                    timeMs=shift(word.timeMs),
                    endTimeMs=if(word.endTimeMs>=0L)shift(word.endTimeMs) else -1L
                )
            }
        )
    }.distinct()
}

private fun parseEnhancedWords(rawContent:String,markers:List<MatchResult>,lineStartMs:Long):Pair<List<LyricWord>,Long>? {
    val parsed=ArrayList<Pair<Long,String>>(markers.size)
    var previous=lineStartMs
    for(index in markers.indices) {
        val markerTime=parseTimestampMatch(markers[index]) ?: return null
        if(markerTime<previous)return null
        previous=markerTime
        val fragmentEnd=if(index+1<markers.size)markers[index+1].range.first else rawContent.length
        val fragment=rawContent.substring(markers[index].range.last+1,fragmentEnd)
        parsed+=markerTime to fragment
    }
    val words=ArrayList<LyricWord>(parsed.size)
    var trailingEndMs=-1L
    for(index in parsed.indices) {
        val (wordStart,fragment)=parsed[index]
        if(index==parsed.lastIndex && fragment.isBlank()) {
            trailingEndMs=wordStart
            break
        }
        val nextStart=if(index+1<parsed.size)parsed[index+1].first else -1L
        val clean=when {
            words.isEmpty() && index==parsed.lastIndex -> fragment.trim()
            words.isEmpty() -> fragment.trimStart()
            index==parsed.lastIndex || (index+1==parsed.lastIndex && parsed.last().second.isBlank()) -> fragment.trimEnd()
            else -> fragment
        }
        if(clean.isNotEmpty()) {
            words+=LyricWord(wordStart,nextStart,clean)
        }
    }
    if(words.isEmpty())return null
    return words to trailingEndMs
}

/** Bounded NetEase YRC verbatim lyrics parser: `[lineStart,lineDur](wordStart,wordDur,0)text`. */
fun parseYrc(text:String):List<LrcLine> {
    require(text.length<=MAX_LYRICS_CHARS) {"Текст песни слишком большой"}
    val lineHeader=Regex("^\\[(\\d{1,9}),(\\d{1,9})](.*)$")
    val wordMarker=Regex("\\((\\d{1,9}),(\\d{1,9})(?:,\\d{1,9})?\\)")
    val lines=ArrayList<LrcLine>()
    var totalWords=0
    text.lineSequence().forEach {raw->
        val header=lineHeader.matchEntire(raw.trim()) ?: return@forEach
        val lineStart=header.groupValues[1].toLongOrNull()?.takeIf {it in 0L..MAX_LYRICS_TIME_MS} ?: return@forEach
        val lineDur=header.groupValues[2].toLongOrNull()?.takeIf {it in 0L..MAX_LYRICS_TIME_MS} ?: return@forEach
        val lineEnd=(lineStart+lineDur).coerceAtMost(MAX_LYRICS_TIME_MS)
        val body=header.groupValues[3]
        val markers=wordMarker.findAll(body).toList()
        if(markers.isEmpty() || body.substring(0,markers.first().range.first).isNotBlank())return@forEach
        val words=ArrayList<LyricWord>(markers.size)
        var prevWordStart=lineStart
        for(index in markers.indices) {
            val m=markers[index]
            val wStart=m.groupValues[1].toLongOrNull()?.takeIf {it in 0L..MAX_LYRICS_TIME_MS} ?: return@forEach
            val wDur=m.groupValues[2].toLongOrNull()?.takeIf {it in 0L..MAX_LYRICS_TIME_MS} ?: return@forEach
            if(wStart<prevWordStart)return@forEach
            prevWordStart=wStart
            val nextPos=if(index+1<markers.size)markers[index+1].range.first else body.length
            val fragment=body.substring(m.range.last+1,nextPos)
            if(fragment.isNotEmpty()) {
                val wEnd=(wStart+wDur).coerceAtMost(MAX_LYRICS_TIME_MS)
                words+=LyricWord(wStart,wEnd,fragment)
            }
        }
        if(words.isNotEmpty()) {
            totalWords+=words.size
            require(totalWords<=MAX_LYRICS_WORDS) {"В тексте слишком много слов"}
            val fullText=words.joinToString("") {it.text}.trim()
            if(fullText.isNotEmpty()) {
                lines+=LrcLine(lineStart,fullText,lineEnd,words)
                require(lines.size<=MAX_LYRICS_LINES) {"В тексте слишком много строк"}
            }
        }
    }
    return lines.sortedBy {it.timeMs}.distinct()
}

fun lyricsResult(result:JSONObject):LyricsResult {
    val plain=result.optText("plainLyrics")
    val synced=result.optText("syncedLyrics")
    require(plain.length<=256_000 && synced.length<=256_000) {"Текст песни слишком большой"}
    val instrumental=result.opt("instrumental")==true
    // The provider that served the text is part of the result: an empty source
    // would be written into the disk cache and shown to the user.
    return LyricsResult(plain=plain,lines=if(instrumental)emptyList() else parseLrc(synced),instrumental=instrumental,source="LRCLIB")
}
