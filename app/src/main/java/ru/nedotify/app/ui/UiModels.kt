package ru.nedotify.app.ui

import androidx.compose.runtime.Immutable
import ru.nedotify.app.data.*
import java.time.YearMonth

@Immutable
data class QueueRow(val id:String,val title:String,val artist:String="",val artwork:String="",val durationMs:Long=0,
    val waveTrace: String? = null) {
    /** The rows used to be pairs; the player screen still reads .first and .second. */
    val first get()=id
    val second get()=title
    /** Cache of [artwork] for allocation-free Media3 metadata comparisons on queue rebuilds. */
    internal var artworkUri: android.net.Uri? = null
}
@Immutable
data class NowPlaying(val id:String="",val title:String="",val artist:String="",val artwork:String="",
    val playing:Boolean=false,val buffering:Boolean=false,val duration:Long=0,
    val shuffle:Boolean=false,val repeat:Int=0,val activeIndex:Int=-1,val queue:List<QueueRow> = emptyList(),
    val playWhenReady:Boolean=false,val error:String?=null,val playbackSpeed:Float=1f,
    val canSkipNext:Boolean=false,val canSkipPrevious:Boolean=false)
data class SearchState(
    val busy: Boolean = false,
    val hits: List<MusicSearchHit> = emptyList(),
    val error: String? = null,
    val warning: String? = null,
    val suggestedQuery: String? = null,
    val moreSections: Set<SearchSection> = emptySet(),
    val excludedBestArtistKeys: Set<CatalogKey> = emptySet(),
    val artistVerdicts: Map<CatalogKey, ArtistCatalogVerdict> = emptyMap(),
)
data class ReportState(val busy:Boolean=true,val report:ListeningReport?=null,val error:String?=null)
internal data class AnnualReportState(
    val requestedYear: Int? = null,
    val report: AnnualListeningReport? = null,
    val failed: Boolean = false,
)
internal data class MonthlyReportState(
    val requestedMonth: YearMonth? = null,
    val report: MonthlyListeningReport? = null,
    val failed: Boolean = false,
)
data class ProfileSaveState(val busy:Boolean=false,val error:String?=null,val revision:Long=0)
data class LyricsState(
    val trackId: String = "",
    val loading: Boolean = false,
    val plain: String = "",
    val lines: List<LrcLine> = emptyList(),
    val error: String? = null,
    val instrumental: Boolean = false,
    val source: String = "",
    val isManual: Boolean = false,
    val translationEnabled: Boolean = false,
    val translationLoading: Boolean = false,
    val translatedLines: List<String> = emptyList(),
    val translationError: String? = null,
    val translationNotice: String? = null,
    val detectedLanguage: String = "",
    val translationTargetCode: String = "",
    val translationFingerprint: String = "",
) {
    internal val hasContent: Boolean get() = instrumental || plain.isNotBlank() || lines.isNotEmpty()
    internal val hasTranslatableText: Boolean get() = !instrumental && (lines.any { it.text.isNotBlank() } || plain.isNotBlank())
}

internal data class ManualLyricsSearchState(
    val trackId: String = "",
    val query: String = "",
    val loading: Boolean = false,
    val candidates: List<ManualLyricsCandidate> = emptyList(),
    val error: String? = null,
    val previewCandidate: ManualLyricsCandidate? = null,
    val previewLoading: Boolean = false,
    val previewResult: LyricsResult? = null,
    val previewError: String? = null,
    val applying: Boolean = false,
)
