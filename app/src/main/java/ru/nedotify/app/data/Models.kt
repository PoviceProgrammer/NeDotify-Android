package ru.nedotify.app.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID
import kotlinx.coroutines.ensureActive

@Entity(tableName = "tracks", indices = [
    Index("source"), Index(value = ["source", "localUri"]), Index("favorite"), Index("addedAt"),
    Index(value = ["addedAt", "id"], orders = [Index.Order.DESC, Index.Order.ASC])
])
data class Track(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String = "Неизвестный исполнитель",
    val album: String = "",
    val durationMs: Long = 0,
    val source: String,
    val sourceId: String = "",
    val sourceUrl: String = "",
    val localUri: String = "",
    val coverUrl: String = "",
    val favorite: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
    val mimeType: String = "",
    @ColumnInfo(defaultValue = "0") val importedPlayCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val importedLastPlayed: Long = 0,
    @ColumnInfo(defaultValue = "0") val importedDownloaded: Boolean = false,
)

/** A verified fallback survives process death; it never makes the track available offline. */
@Entity(tableName = "provider_mappings", primaryKeys = ["trackId", "source"],
    foreignKeys = [ForeignKey(entity=Track::class,parentColumns=["id"],childColumns=["trackId"],onDelete=ForeignKey.CASCADE)])
data class ProviderMapping(val trackId:String,val source:String,val sourceId:String,
    val title:String,val artist:String,val album:String,val durationMs:Long) {
    fun candidate()=Track("$source:$sourceId",title,artist,album,durationMs,source,sourceId)
    companion object {
        fun verified(track:Track,candidate:Track):ProviderMapping? =
            ResolutionIdentity.admitted(track,listOf(candidate))?.let {
                ProviderMapping(track.id,it.source,it.sourceId,it.title,it.artist,it.album,it.durationMs)
            }
    }
}

@Entity(tableName="local_track_aliases",indices=[Index("trackId")],
    foreignKeys=[ForeignKey(entity=Track::class,parentColumns=["id"],childColumns=["trackId"],onDelete=ForeignKey.CASCADE)])
data class LocalTrackAlias(@PrimaryKey val portableId:String,val trackId:String)

@Entity(tableName = "playlists")
data class Playlist(@PrimaryKey val id: String, val name: String, val createdAt: Long = System.currentTimeMillis())

@Entity(tableName = "smart_playlists")
data class SmartPlaylist(@PrimaryKey val id: String, val name: String, val rulesJson: String,
    val createdAt: Long = System.currentTimeMillis())

@Entity(tableName = "playlist_tracks", primaryKeys = ["playlistId", "trackId"],
    foreignKeys = [ForeignKey(entity=Playlist::class,parentColumns=["id"],childColumns=["playlistId"],onDelete=ForeignKey.CASCADE),
        ForeignKey(entity=Track::class,parentColumns=["id"],childColumns=["trackId"],onDelete=ForeignKey.CASCADE)],
    indices = [Index("trackId"), Index(value = ["playlistId", "position", "trackId"])])
data class PlaylistTrack(
    val playlistId: String,
    val trackId: String,
    val position: Int,
    @ColumnInfo(defaultValue = "0") val savedByUser: Boolean = false,
    val availability: String? = null,
)

@Entity(tableName = "track_availability")
data class TrackAvailabilityEntry(
    @PrimaryKey val trackId: String,
    val status: String,
    val reason: String = "",
    val checkedAt: Long = 0L,
)

data class PlaylistTrackAvailabilityRow(val trackId: String, val availability: String)
data class PlaylistAvailabilitySummaryRow(
    val playlistId: String,
    val total: Int,
    val unavailableCount: Int,
    val offlineCount: Int,
)

@Entity(tableName = "history", indices = [
    Index("trackId"), Index("startedAt"),
    Index(value = ["trackId", "startedAt"], orders = [Index.Order.ASC, Index.Order.DESC])
])
data class ListeningSession(
    @PrimaryKey val id: String,
    val trackId: String,
    val startedAt: Long,
    val listenedMs: Long,
    val completed: Boolean,
    @ColumnInfo(defaultValue = "0") val selectedByUser: Boolean = false,
    @ColumnInfo(defaultValue = "0") val earlySkip: Boolean = false,
) {
    // Transport only. The durable end reason belongs to wave_events, not the history schema.
    @field:Ignore @Transient internal var manualNextAt: Long? = null
}

data class PlaylistWithCount(@Embedded val playlist: Playlist, val count: Int)
data class PlaylistCover(val playlistId:String,val coverUrl:String)

/** A consistent Room snapshot; file parsing and JSON work happen outside the transaction. */
data class BackupSnapshot(val tracks:List<Track>,val playlists:List<Playlist>,
    val links:List<PlaylistTrack>,val history:List<ListeningSession>,val smartPlaylists:List<SmartPlaylist> = emptyList(),
    val localAliases:List<LocalTrackAlias> = emptyList(),val totalSessions:Int=history.size)
data class ResolvedStream(
    val url: String,
    val mimeType: String? = null,
    val expiresAt: Long = 0,
    val requestedQuality: String? = null,
    val userAgent: String? = null,
    val referer: String? = null,
    val stripReferer: Boolean = false,
    val clientName: String? = null,
) {
    internal fun mediaSourceTag(origin: String): MediaSourceTag = MediaSourceTag(
        source = origin,
        userAgent = userAgent,
        referer = referer,
        stripReferer = stripReferer,
    )
}
data class SearchTrack(val id:String,val title:String,val artist:String,val album:String="",val source:String="local",val coverUrl:String="")

data class SearchLibraryEntry(
    @Embedded val track: SearchTrack,
    val localUri: String,
    val mimeType: String,
    val durationMs: Long,
    val downloadedBytes: Long,
    val downloadGeneration: String = "",
) {
    val localCandidate: Boolean get() = localUri.isNotBlank() || downloadedBytes > 0
}

@Entity(tableName="offline_downloads",
    foreignKeys=[ForeignKey(entity=Track::class,parentColumns=["id"],childColumns=["trackId"],onDelete=ForeignKey.CASCADE)],
    indices = [Index(value = ["state", "updatedAt", "trackId", "retryNotBefore"])])
data class OfflineDownload(@PrimaryKey val trackId:String,val generation:String,val state:String="queued",
    val bytes:Long=0,val total:Long=-1,val percent:Float=-1f,val error:String="",
    val uri:String="",val mimeType:String="",val updatedAt:Long=System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val retryNotBefore: Long = 0,
    @ColumnInfo(defaultValue = "0") val retryAttempts: Int = 0)

data class DownloadWithTrack(@Embedded val download:OfflineDownload,
    @Relation(parentColumn="trackId",entityColumn="id") val track:Track)

@Entity(tableName = "wave_recordings", indices = [Index(value = ["artistKey", "titleKey"])])
data class WaveRecording(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val artist: String,
    val artistKey: String,
    val titleKey: String,
    val durationMs: Long,
    val mbid: String?,
    val isrc: String?,
    val reliableCredit: Boolean,
    val blockedAt: Long? = null,
)

/** Source identifiers and reasons are retained independently of the library track row. */
@Entity(tableName = "wave_recording_links",
    foreignKeys = [ForeignKey(entity = WaveRecording::class, parentColumns = ["id"], childColumns = ["recordingId"])],
    indices = [Index("recordingId"), Index(value = ["source", "sourceId"])])
data class WaveRecordingLink(
    @PrimaryKey val trackId: String,
    val recordingId: Long,
    val source: String,
    val sourceId: String,
    val reason: String,
    val linkedAt: Long,
)

@Entity(tableName = "wave_events",
    foreignKeys = [ForeignKey(entity = WaveRecording::class, parentColumns = ["id"], childColumns = ["recordingId"])],
    indices = [Index("recordingId"), Index("occurredAt"), Index("trackId")])
data class WaveEvent(
    @PrimaryKey val id: String,
    val recordingId: Long,
    val trackId: String?,
    val sessionId: String?,
    val kind: String,
    val occurredAt: Long,
)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM wave_recordings WHERE blockedAt IS NOT NULL ORDER BY blockedAt DESC, id DESC")
    fun observeWaveBlocked(): kotlinx.coroutines.flow.Flow<List<WaveRecording>>

    @Query("""SELECT r.id AS recordingId, r.title, r.artist, r.artistKey, COALESCE(r.blockedAt, 0) AS blockedAt,
        (SELECT l.trackId FROM wave_recording_links l WHERE l.recordingId=r.id ORDER BY l.linkedAt DESC LIMIT 1) AS trackId,
        COALESCE((SELECT t.coverUrl FROM wave_recording_links l JOIN tracks t ON t.id=l.trackId
            WHERE l.recordingId=r.id AND TRIM(t.coverUrl)!='' ORDER BY l.linkedAt DESC LIMIT 1), '') AS coverUrl,
        EXISTS(SELECT 1 FROM wave_recording_links l JOIN tracks t ON t.id=l.trackId
            LEFT JOIN offline_downloads d ON d.trackId=t.id AND d.state='complete'
            WHERE l.recordingId=r.id AND (t.localUri!='' OR d.trackId IS NOT NULL)) AS downloaded
        FROM wave_recordings r
        WHERE r.blockedAt IS NOT NULL
        ORDER BY r.blockedAt DESC, r.id DESC""")
    fun observeDislikedTracks(): kotlinx.coroutines.flow.Flow<List<DislikedTrackRow>>

    @RawQuery(observedEntities = [Track::class, ListeningSession::class, PlaylistTrack::class, WaveRecording::class, WaveEvent::class])
    fun observeYourSoundChanges(query: androidx.sqlite.db.SupportSQLiteQuery): kotlinx.coroutines.flow.Flow<Int>

    @Query("""SELECT t.* FROM tracks t WHERE t.favorite=1 OR t.importedPlayCount>0
        OR EXISTS(SELECT 1 FROM playlist_tracks p WHERE p.trackId=t.id)
        OR EXISTS(SELECT 1 FROM history h WHERE h.trackId=t.id AND h.listenedMs>0)""")
    suspend fun familiarWaveTracks(): List<Track>

    @Query("""SELECT DISTINCT w.recordingId FROM wave_recording_links w JOIN tracks t ON t.id=w.trackId
        WHERE t.favorite=1 OR t.importedPlayCount>0
        OR EXISTS(SELECT 1 FROM playlist_tracks p WHERE p.trackId=t.id)
        OR EXISTS(SELECT 1 FROM history h WHERE h.trackId=t.id AND h.listenedMs>0)""")
    suspend fun familiarWaveRecordings(): List<Long>

    @Query("""SELECT DISTINCT t.* FROM playlist_tracks seed
        JOIN playlist_tracks nearby ON nearby.playlistId=seed.playlistId
            AND nearby.position BETWEEN seed.position-5 AND seed.position+5 AND nearby.trackId!=seed.trackId
        JOIN tracks t ON t.id=nearby.trackId WHERE seed.trackId IN (:seedIds) ORDER BY t.id LIMIT 40""")
    suspend fun wavePlaylistNeighbors(seedIds: List<String>): List<Track>

    @Query("SELECT * FROM wave_recordings WHERE id=:id")
    suspend fun waveRecording(id: Long): WaveRecording?

    @Query("SELECT * FROM wave_recordings WHERE id IN (:ids)")
    suspend fun waveRecordings(ids: List<Long>): List<WaveRecording>

    @Query("SELECT * FROM wave_recordings WHERE artistKey=:artistKey AND titleKey=:titleKey ORDER BY id")
    suspend fun matchingWaveRecordings(artistKey: String, titleKey: String): List<WaveRecording>

    @Query("SELECT * FROM wave_recording_links WHERE trackId=:trackId")
    suspend fun waveRecordingLink(trackId: String): WaveRecordingLink?

    @Query("SELECT DISTINCT recordingId FROM wave_recording_links WHERE source=:source AND sourceId=:sourceId LIMIT 2")
    suspend fun waveSourceRecordings(source: String, sourceId: String): List<Long>

    @Insert suspend fun insertWaveRecording(recording: WaveRecording): Long
    @Insert suspend fun insertWaveRecordingLink(link: WaveRecordingLink)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertWaveEvent(event: WaveEvent)

    // Only the wave needs this projection. Avoid walking every historical play during a refill.
    @Query("""SELECT t.*, EXISTS(SELECT 1 FROM offline_downloads d WHERE d.trackId=t.id AND d.state='complete') AS downloaded,
        EXISTS(SELECT 1 FROM playlist_tracks p WHERE p.trackId=t.id AND p.savedByUser=1) AS playlistSaved,
        EXISTS(SELECT 1 FROM playlist_tracks p WHERE p.trackId=t.id) AS playlistLinked,
        MAX(t.importedLastPlayed, COALESCE((SELECT MAX(h.startedAt) FROM history h
            WHERE h.trackId=t.id AND h.startedAt<=:now AND h.listenedMs>0), 0)) AS lastPlayed,
        0 AS listenedMs, 0 AS playCount, 0 AS meaningfulPlays, 0 AS listeningDays, 0 AS recentMeaningfulPlays,
        0 AS lastMeaningfulPlay, 0 AS manualReplays, 0 AS recentEarlySkips
        FROM tracks t ORDER BY t.favorite DESC, t.addedAt DESC, t.id""")
    suspend fun waveRows(now: Long): List<DiscoveryCandidate>

    @Query("SELECT * FROM history WHERE startedAt BETWEEN :since AND :now AND listenedMs>0 ORDER BY startedAt,id")
    suspend fun waveSessions(since: Long, now: Long): List<ListeningSession>

    @Query("SELECT w.* FROM wave_recording_links w JOIN tracks t ON w.trackId=t.id")
    suspend fun libraryWaveLinks(): List<WaveRecordingLink>

    @Transaction suspend fun linkWaveLibrary(tracks: List<Track>, at: Long): Map<String, Long> {
        val ids = libraryWaveLinks().associate { it.trackId to it.recordingId }
        return ensureWaveLibraryLinks(tracks, ids, at)
    }

    @Transaction suspend fun ensureWaveLibraryLinks(tracks: List<Track>, known: Map<String, Long>, at: Long): Map<String, Long> {
        val added = mutableMapOf<String, Long>()
        for (track in tracks) if (track.id !in known && track.id !in added) {
            added[track.id] = registerWaveRecording(track, at)
        }
        return if (added.isEmpty()) known else known + added
    }

    @Query("SELECT * FROM wave_events WHERE occurredAt >= :since ORDER BY occurredAt, id")
    suspend fun waveEventsSince(since: Long): List<WaveEvent>

    @Query("""SELECT e.recordingId, r.artistKey, e.kind, e.occurredAt AS atMs, h.listenedMs, e.id, e.sessionId,
        e.trackId FROM wave_events e
        JOIN wave_recordings r ON r.id=e.recordingId LEFT JOIN history h ON h.id=e.sessionId
        WHERE e.occurredAt>=:since AND e.kind IN ('LIKE','UNLIKE','EARLY_SKIP','FINISH','LISTEN') AND (e.sessionId IS NULL OR h.id IS NOT NULL)
        ORDER BY e.occurredAt DESC, e.id LIMIT 200""")
    fun observeWaveFeedback(since: Long): kotlinx.coroutines.flow.Flow<List<WaveFeedbackRow>>

    @Query("UPDATE wave_recordings SET mbid=COALESCE(mbid,:mbid), isrc=COALESCE(isrc,:isrc) WHERE id=:id")
    suspend fun enrichWaveIdentifiers(id: Long, mbid: String?, isrc: String?)

    @Query("UPDATE wave_recordings SET blockedAt=:at WHERE id=:id AND blockedAt IS NULL")
    suspend fun blockWaveRecording(id: Long, at: Long): Int

    @Query("UPDATE wave_recordings SET blockedAt=NULL WHERE id=:id AND blockedAt IS NOT NULL")
    suspend fun unblockWaveRecording(id: Long): Int

    @Query("DELETE FROM wave_events WHERE trackId=:id AND kind IN ('SHOW','LISTEN','EARLY_SKIP','FINISH','LIKE','UNLIKE','$WAVE_MANUAL_NEXT')")
    suspend fun deleteWaveTrackActivity(id: String)

    @Transaction suspend fun registerWaveRecording(
        track: Track,
        at: Long,
        mbid: String? = null,
        isrc: String? = null,
    ): Long {
        val identity = WaveIdentity.of(track, mbid, isrc)
        waveRecordingLink(track.id)?.let { existing ->
            val canonical = waveRecording(existing.recordingId)
            if (canonical != null && identity.match(canonical) != null) {
                enrichWaveIdentifiers(canonical.id, identity.mbid, identity.isrc)
            }
            return existing.recordingId
        }
        val nativeId = if (track.source != "local" && track.sourceId.isNotBlank()) {
            waveSourceRecordings(track.source, track.sourceId).singleOrNull()
        } else null
        val matching = if (nativeId == null && identity.artistKey.isNotBlank() && identity.titleKey.isNotBlank()) {
            matchingWaveRecordings(identity.artistKey, identity.titleKey).mapNotNull { recording ->
                identity.match(recording)?.let { recording.id to it }
            }.singleOrNull()
        } else null
        val match = nativeId?.let { it to WaveLinkReason.PROVIDER_ID } ?: matching
        val id = match?.first ?: insertWaveRecording(WaveRecording(
            title = track.title, artist = track.artist, artistKey = identity.artistKey, titleKey = identity.titleKey,
            durationMs = identity.durationMs, mbid = identity.mbid, isrc = identity.isrc,
            reliableCredit = identity.reliableCredit,
        ))
        if (matching != null) enrichWaveIdentifiers(id, identity.mbid, identity.isrc)
        insertWaveRecordingLink(WaveRecordingLink(
            track.id, id, track.source, track.sourceId, (match?.second ?: WaveLinkReason.NEW).name, at,
        ))
        return id
    }

    @Transaction suspend fun recordWaveEvent(
        track: Track,
        kind: WaveEventKind,
        at: Long,
        sessionId: String? = null,
        eventId: String = UUID.randomUUID().toString(),
    ) {
        val id = registerWaveRecording(track, at)
        insertWaveEvent(WaveEvent(eventId, id, track.id, sessionId, kind.name, at))
    }

    @Transaction suspend fun dislikeForWave(track: Track, at: Long) {
        val id = registerWaveRecording(track, at)
        if (blockWaveRecording(id, at) != 0) {
            insertWaveEvent(WaveEvent(UUID.randomUUID().toString(), id, track.id, null, WaveEventKind.DISLIKE.name, at))
        }
    }

    @Transaction suspend fun undoWaveDislike(id: Long, at: Long) {
        if (unblockWaveRecording(id) != 0) {
            insertWaveEvent(WaveEvent(UUID.randomUUID().toString(), id, null, null, WaveEventKind.UNBLOCK.name, at))
        }
    }

    @Transaction suspend fun reblockWaveRecording(id: Long, at: Long) {
        if (blockWaveRecording(id, at) != 0) {
            insertWaveEvent(WaveEvent(UUID.randomUUID().toString(), id, null, null, WaveEventKind.DISLIKE.name, at))
        }
    }
    @Query("SELECT EXISTS(SELECT 1 FROM tracks LIMIT 1) OR EXISTS(SELECT 1 FROM playlists LIMIT 1)")
    suspend fun hasUserData(): Boolean

    @Query("SELECT * FROM tracks ORDER BY addedAt DESC,id") fun observeTracks(): kotlinx.coroutines.flow.Flow<List<Track>>
    @Query("SELECT COUNT(*) FROM tracks WHERE favorite=1") fun observeFavoriteCount():kotlinx.coroutines.flow.Flow<Int>
    @Query("SELECT * FROM tracks WHERE id=:id") suspend fun track(id: String): Track?
    @Query("""
        SELECT * FROM tracks WHERE id IN (
            SELECT trackId FROM history ORDER BY startedAt DESC LIMIT 100
        )
        UNION
        SELECT * FROM (SELECT * FROM tracks ORDER BY addedAt DESC LIMIT 100)
    """)
    suspend fun recentLyricsCandidates(): List<Track>
    @Query("SELECT * FROM tracks WHERE source='local' AND localUri=:uri ORDER BY addedAt,id LIMIT 1") suspend fun localTrack(uri:String):Track?
    @Query("SELECT EXISTS(SELECT 1 FROM tracks WHERE coverUrl=:cover)") suspend fun usesArtwork(cover:String):Boolean
    @Query("SELECT * FROM tracks WHERE id IN (:ids)") suspend fun tracks(ids:List<String>):List<Track>
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun ensureTracks(tracks:List<Track>)
    @Upsert suspend fun put(track: Track)
    @Transaction suspend fun remember(track:Track) {putTrack(track)}
    @Transaction suspend fun rememberSession(track:Track,session:ListeningSession) {
        if(DeletedTracks.isDeleted(track.id) || !DeletedTracks.accepts(session))return
        remember(track);putSession(session)
        val listenThreshold = meaningfulWaveMs(track.durationMs)
        val kind = when {
            session.earlySkip -> WaveEventKind.EARLY_SKIP
            session.completed && session.listenedMs >= listenThreshold -> WaveEventKind.FINISH
            session.id.startsWith("wave:") && session.listenedMs >= listenThreshold -> WaveEventKind.LISTEN
            else -> null
        }
        if (kind != null) {
            recordWaveEvent(track, kind, System.currentTimeMillis(), session.id, "${kind.name}:${session.id}")
        } else if (session.listenedMs < listenThreshold) {
            val at = session.manualNextAt ?: return
            val recording = registerWaveRecording(track, at)
            session.manualNextEvent(recording, track.durationMs)?.let { insertWaveEvent(it) }
        }
    }
    @Upsert suspend fun putAll(tracks: List<Track>)
    /**
     * A scan of the media store refreshes the rows the library has and adds the ones it does
     * not have. A row the user deleted is not added again: the delete took its history, its
     * playlist entries and its offline row away, and the row alone would be a half-restored
     * track.
     */
    @Transaction suspend fun refresh(tracks:List<Track>) {
        val alive=tracks.filter { !DeletedTracks.isDeleted(it.id) }
        if(alive.isEmpty())return
        val old=alive.map {it.id}.chunked(900).flatMap {this.tracks(it)}.associateBy {it.id}
        putAll(alive.map {item->item.preservingLibraryState(old[item.id],refreshLocalMetadata=true)})
    }
    @Transaction suspend fun favorite(track:Track) {
        DeletedTracks.restore(track.id)
        val wasFavorite = this.track(track.id)?.favorite ?: track.favorite
        ensureTracks(listOf(track));toggleFavorite(track.id)
        recordWaveEvent(track, if (wasFavorite) WaveEventKind.UNLIKE else WaveEventKind.LIKE, System.currentTimeMillis())
    }
    @Query("UPDATE tracks SET favorite=NOT favorite WHERE id=:id") suspend fun toggleFavorite(id: String)
    @Query("UPDATE tracks SET favorite=1 WHERE id=:id") suspend fun markFavorite(id: String)
    @Query("SELECT * FROM tracks WHERE favorite=1 AND durationMs BETWEEN :minimum AND :maximum")
    suspend fun transferFavorites(minimum:Long,maximum:Long): List<Track>
    @Transaction suspend fun addTransferredFavorite(track:Track) {
        DeletedTracks.restore(track.id)
        ensureTracks(listOf(track))
        markFavorite(track.id)
    }
    @Query("SELECT * FROM tracks ORDER BY addedAt DESC,id") suspend fun allTracks(): List<Track>
    @Query("SELECT * FROM provider_mappings WHERE trackId=:id ORDER BY source") suspend fun providerMappings(id:String):List<ProviderMapping>
    @Upsert suspend fun putProviderMapping(mapping:ProviderMapping)
    @Query("DELETE FROM provider_mappings WHERE trackId=:trackId AND source=:source AND sourceId=:sourceId")
    suspend fun deleteProviderMapping(trackId: String, source: String, sourceId: String)
    @Query("SELECT * FROM local_track_aliases") suspend fun localTrackAliases():List<LocalTrackAlias>
    @Upsert suspend fun putLocalTrackAliases(aliases:List<LocalTrackAlias>)
    @Query("DELETE FROM history WHERE trackId=:id") suspend fun deleteTrackHistory(id:String)
    @Query("DELETE FROM tracks WHERE id=:id") suspend fun deleteTrackRow(id:String)
    @Transaction suspend fun deleteTrack(id:String) {
        deleteTrackHistory(id)
        deleteWaveTrackActivity(id)
        deleteTrackAvailability(id)
        deleteTrackRow(id)
    }
    @Query("SELECT * FROM playlists ORDER BY createdAt,id") suspend fun allPlaylists():List<Playlist>
    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId,position,trackId") suspend fun allPlaylistLinks():List<PlaylistTrack>
    @Query("SELECT * FROM history ORDER BY startedAt,id") suspend fun allSessions():List<ListeningSession>
    @Query("SELECT * FROM history WHERE id IN (:ids)") suspend fun sessions(ids:List<String>):List<ListeningSession>
    @Query("SELECT * FROM history ORDER BY startedAt DESC,id DESC LIMIT 100000") suspend fun exportSessions():List<ListeningSession>
    @Query("SELECT COUNT(*) FROM history") suspend fun sessionCount():Int
    @Query("SELECT * FROM smart_playlists ORDER BY createdAt DESC,id")
    fun smartPlaylists():kotlinx.coroutines.flow.Flow<List<SmartPlaylist>>
    @Query("SELECT * FROM smart_playlists ORDER BY createdAt,id") suspend fun allSmartPlaylists():List<SmartPlaylist>
    @Query("SELECT * FROM smart_playlists WHERE id=:id")
    fun observeSmartPlaylist(id:String):kotlinx.coroutines.flow.Flow<SmartPlaylist?>
    @Upsert suspend fun putSmartPlaylist(playlist:SmartPlaylist)
    @Query("UPDATE smart_playlists SET name=:name,rulesJson=:rules WHERE id=:id")
    suspend fun editSmartPlaylist(id:String,name:String,rules:String):Int
    @Query("DELETE FROM smart_playlists WHERE id=:id") suspend fun deleteSmartPlaylist(id:String)
    @Query(DISCOVERY_CANDIDATES_SQL)
    fun observeDiscoveryCandidates(now:Long):kotlinx.coroutines.flow.Flow<List<DiscoveryCandidate>>
    @Query("""SELECT CASE
        WHEN EXISTS(SELECT 1 FROM tracks WHERE favorite=1) THEN 1
        WHEN EXISTS(SELECT 1 FROM playlist_tracks) THEN 1
        WHEN EXISTS(SELECT 1 FROM history h JOIN tracks t ON t.id=h.trackId WHERE """ +
            MEANINGFUL_LISTEN_DURATION_SQL + """ AND h.startedAt<=CAST(strftime('%s','now') AS INTEGER)*1000+999) THEN 1
        ELSE EXISTS(SELECT 1 FROM tracks WHERE importedPlayCount>0)
        END""")
    fun observeHomeTasteAvailable():kotlinx.coroutines.flow.Flow<Boolean>
    @RawQuery(observedEntities=[Track::class,ListeningSession::class,OfflineDownload::class,PlaylistTrack::class])
    fun observeDiscoveryChanges(query:androidx.sqlite.db.SupportSQLiteQuery):kotlinx.coroutines.flow.Flow<Int>
    @Query(DISCOVERY_CANDIDATES_SQL) suspend fun allDiscoveryCandidates(now:Long):List<DiscoveryCandidate>
    @Query(FLOW_DISCOVERY_CANDIDATES_SQL) suspend fun discoveryCandidates(now:Long):List<DiscoveryCandidate>
    @Transaction suspend fun backupSnapshot():BackupSnapshot =
        BackupSnapshot(allTracks(),allPlaylists(),allPlaylistLinks(),allSessions(),allSmartPlaylists(),localTrackAliases())
    @Transaction suspend fun exportSnapshot():BackupSnapshot =
        BackupSnapshot(allTracks(),allPlaylists(),allPlaylistLinks(),exportSessions(),allSmartPlaylists(),totalSessions=sessionCount())
    @Transaction suspend fun restoreBackup(backup:LibraryBackup,libraryId:String) {
        // Preflight every collision before writing; Room rolls the whole merge back on failure.
        val relevantHistory=backup.history.map {it.id}.chunked(900).flatMap {sessions(it)}
        val plan=BackupMerge.plan(BackupSnapshot(allTracks(),allPlaylists(),allPlaylistLinks(),relevantHistory,
            allSmartPlaylists(),localTrackAliases()),backup,libraryId)
        // Preflight already validates every collision; bulk inserts avoid per-row SELECT/UPDATE.
        writeBatches(plan.tracks.chunked(250)) { putAll(it) }
        writeBatches(plan.playlists.chunked(250)) { putPlaylists(it) }
        writeBatches(plan.links.chunked(500)) { addLinks(it) }
        writeBatches(plan.history.chunked(500)) { putSessions(it) }
        writeBatches(plan.smartPlaylists.chunked(250)) { putSmartPlaylists(it) }
        putLocalTrackAliases(plan.localAliases)
        // The restore brings the rows of the backup back into the library: a track the user
        // deleted before the restore is in the library again, and the tombstone of the delete
        // must not survive it.
        plan.tracks.forEach { DeletedTracks.restore(it.id) }
    }
    @Query("UPDATE tracks SET localUri=:uri,mimeType=:mime WHERE id=:id AND source='local'")
    suspend fun attachLocal(id:String,uri:String,mime:String):Int
    @Query("SELECT id,title,artist,album,source,coverUrl FROM tracks WHERE localUri!='' OR id IN (SELECT trackId FROM offline_downloads WHERE state='complete') ORDER BY addedAt DESC,id LIMIT :limit OFFSET :offset")
    suspend fun searchPage(limit:Int,offset:Int):List<SearchTrack>
    @Query("SELECT id,title,artist,album,source,coverUrl FROM tracks WHERE localUri!='' OR id IN (SELECT trackId FROM offline_downloads WHERE state='complete') ORDER BY addedAt DESC,id")
    suspend fun playableSearchTracks(): List<SearchTrack>
    @Query("""
        SELECT t.id,t.title,t.artist,t.album,t.source,t.coverUrl,t.localUri,t.mimeType,t.durationMs,
               COALESCE(d.bytes,0) AS downloadedBytes, COALESCE(d.generation,'') AS downloadGeneration
        FROM tracks AS t
        LEFT JOIN offline_downloads AS d ON t.id=d.trackId AND d.state='complete'
        WHERE t.localUri!='' OR d.trackId IS NOT NULL OR t.source='vk'
        ORDER BY t.addedAt DESC,t.id
    """)
    fun observeSearchLibrary(): kotlinx.coroutines.flow.Flow<List<SearchLibraryEntry>>
    @Query("SELECT p.*,COUNT(pt.trackId) AS count FROM playlists p LEFT JOIN playlist_tracks pt ON pt.playlistId=p.id GROUP BY p.id ORDER BY p.createdAt DESC,p.id")
    fun playlists(): kotlinx.coroutines.flow.Flow<List<PlaylistWithCount>>
    @Query("SELECT p.id AS playlistId, COALESCE((SELECT t.coverUrl FROM playlist_tracks pt JOIN tracks t ON t.id=pt.trackId WHERE pt.playlistId=p.id AND TRIM(t.coverUrl)!='' ORDER BY pt.position,pt.trackId LIMIT 1),'') AS coverUrl FROM playlists p")
    fun playlistCovers():kotlinx.coroutines.flow.Flow<List<PlaylistCover>>
    @Query("SELECT t.* FROM tracks t JOIN playlist_tracks pt ON t.id=pt.trackId WHERE pt.playlistId=:id ORDER BY pt.position,pt.trackId")
    suspend fun playlistTracks(id: String): List<Track>
    @Query("SELECT t.* FROM tracks t JOIN playlist_tracks pt ON t.id=pt.trackId WHERE pt.playlistId=:id AND t.durationMs BETWEEN :minimum AND :maximum")
    suspend fun transferPlaylistCandidates(id:String,minimum:Long,maximum:Long): List<Track>
    @Query("SELECT t.* FROM tracks t JOIN playlist_tracks pt ON t.id=pt.trackId WHERE pt.playlistId=:id ORDER BY pt.position,pt.trackId")
    fun observePlaylist(id:String):kotlinx.coroutines.flow.Flow<List<Track>>
    @Upsert suspend fun putPlaylist(playlist: Playlist)
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun ensurePlaylist(playlist: Playlist)
    @Query("SELECT EXISTS(SELECT 1 FROM playlists WHERE id=:id)") suspend fun hasPlaylist(id:String):Boolean
    @Query("SELECT EXISTS(SELECT 1 FROM playlist_tracks WHERE playlistId=:playlistId AND trackId=:trackId)")
    suspend fun hasPlaylistTrack(playlistId:String,trackId:String):Boolean
    @Query("SELECT * FROM track_availability")
    fun observeTrackAvailability(): kotlinx.coroutines.flow.Flow<List<TrackAvailabilityEntry>>
    @Upsert suspend fun putTrackAvailability(entry: TrackAvailabilityEntry)
    @Upsert suspend fun putTrackAvailabilityBatch(entries: List<TrackAvailabilityEntry>)
    @Query("DELETE FROM track_availability WHERE trackId=:trackId")
    suspend fun deleteTrackAvailability(trackId: String)
    @Query("""DELETE FROM track_availability
        WHERE trackId NOT IN (SELECT id FROM tracks WHERE source='local')
          AND (
              (status='available' AND checkedAt < :availableCutoff)
              OR (status='unavailable' AND checkedAt < :unavailableCutoff)
              OR (status NOT IN ('available', 'unavailable') AND checkedAt < :otherCutoff)
          )""")
    suspend fun pruneExpiredTrackAvailability(
        availableCutoff: Long,
        unavailableCutoff: Long,
        otherCutoff: Long,
    )
    @Query("DELETE FROM track_availability WHERE trackId NOT IN (SELECT id FROM tracks WHERE source='local')")
    suspend fun clearNonLocalTrackAvailability()
    @Query("UPDATE playlist_tracks SET availability=NULL WHERE trackId NOT IN (SELECT id FROM tracks WHERE source='local')")
    suspend fun clearNonLocalPlaylistTrackAvailability()
    @Query("UPDATE playlist_tracks SET availability=:availability WHERE playlistId=:playlistId AND trackId=:trackId")
    suspend fun setPlaylistTrackAvailability(playlistId: String, trackId: String, availability: String?)
    @Query("UPDATE playlist_tracks SET availability=:availability WHERE trackId=:trackId")
    suspend fun updatePlaylistAvailabilityForTrack(trackId: String, availability: String?)
    @Query("SELECT trackId, availability FROM playlist_tracks WHERE playlistId=:playlistId AND availability IS NOT NULL")
    fun observePlaylistAvailability(playlistId: String): kotlinx.coroutines.flow.Flow<List<PlaylistTrackAvailabilityRow>>
    @Query("""SELECT pt.playlistId AS playlistId, COUNT(*) AS total,
        SUM(CASE
            WHEN d.trackId IS NOT NULL THEN 0
            WHEN t.source='local' THEN CASE
                WHEN t.localUri='' THEN 1
                WHEN ta.status='unavailable' THEN 1
                WHEN ta.trackId IS NULL AND pt.availability='unavailable' THEN 1
                ELSE 0
            END
            WHEN t.source='hitmos' THEN 1
            WHEN ta.status='available' AND ta.checkedAt > 0
                 AND ta.checkedAt >= (CAST(strftime('%s','now') AS INTEGER) * 1000 - 1800000) THEN 0
            WHEN ta.status='unavailable' AND ta.checkedAt > 0
                 AND ta.checkedAt >= (CAST(strftime('%s','now') AS INTEGER) * 1000 - 21600000) THEN 1
            WHEN ta.trackId IS NULL AND pt.availability='unavailable' THEN 1
            ELSE 0
        END) AS unavailableCount,
        SUM(CASE
            WHEN d.trackId IS NOT NULL THEN 1
            WHEN t.localUri!='' AND NOT (
                ta.status='unavailable' OR (ta.trackId IS NULL AND pt.availability='unavailable')
            ) THEN 1
            ELSE 0
        END) AS offlineCount
        FROM playlist_tracks pt JOIN tracks t ON t.id=pt.trackId
        LEFT JOIN offline_downloads d ON d.trackId=t.id AND d.state='complete'
        LEFT JOIN track_availability ta ON ta.trackId=t.id
        GROUP BY pt.playlistId""")
    fun observePlaylistAvailabilitySummaries(): kotlinx.coroutines.flow.Flow<List<PlaylistAvailabilitySummaryRow>>

    @Transaction suspend fun appendTransferredTrack(playlistId:String,track:Track,newPlaylist:Playlist?,availability:String?=null) {
        if(newPlaylist!=null)ensurePlaylist(newPlaylist)
        if(!hasPlaylist(playlistId))throw SourceFailure("Плейлист назначения удалён")
        val position=nextPosition(playlistId)
        if(position<0)throw SourceFailure("Слишком большой плейлист")
        DeletedTracks.restore(track.id)
        putTrack(track)
        addLink(PlaylistTrack(playlistId,track.id,position,savedByUser=true,availability=availability))
        markPlaylistSave(playlistId,track.id)
    }
    @Upsert suspend fun putPlaylists(playlists:List<Playlist>)
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun addLinks(links:List<PlaylistTrack>)
    @Upsert suspend fun putSessions(sessions:List<ListeningSession>)
    @Upsert suspend fun putSmartPlaylists(playlists:List<SmartPlaylist>)
    @Query("SELECT COALESCE(MAX(position),-1)+1 FROM playlist_tracks WHERE playlistId=:id") suspend fun nextPosition(id:String):Int
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addLink(link: PlaylistTrack)
    @Query("UPDATE playlist_tracks SET savedByUser=1 WHERE playlistId=:playlistId AND trackId=:trackId AND savedByUser=0")
    suspend fun markPlaylistSave(playlistId: String, trackId: String)
    @Transaction suspend fun addToPlaylist(playlistId: String, track: Track) {
        DeletedTracks.restore(track.id)
        putTrack(track)
        addLink(PlaylistTrack(playlistId,track.id,nextPosition(playlistId),savedByUser=true))
        markPlaylistSave(playlistId,track.id)
    }
    /** Resolve the source outside Room, then commit the playlist and its ordered tracks together. */
    @Transaction suspend fun importPlaylist(playlist:Playlist, tracks:List<Track>) {
        putPlaylist(playlist)
        val distinct=tracks.distinctBy {it.id}
        var position=nextPosition(playlist.id)
        if(position<0 || position.toLong()+distinct.size>Int.MAX_VALUE)
            throw SourceFailure("Слишком большой плейлист")
        distinct.forEach {track->
            DeletedTracks.restore(track.id)
            putTrack(track)
            addLink(PlaylistTrack(playlist.id,track.id,position++))
        }
    }
    @Query("DELETE FROM playlists WHERE id=:id") suspend fun deletePlaylist(id:String)
    @Query("DELETE FROM playlist_tracks WHERE playlistId=:playlistId AND trackId=:trackId")
    suspend fun removeFromPlaylist(playlistId:String,trackId:String):Int
    @Query("UPDATE playlists SET name=:name WHERE id=:id") suspend fun renamePlaylist(id:String,name:String)
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun insertSession(session:ListeningSession)
    @Query("SELECT * FROM history WHERE id=:id") suspend fun session(id:String):ListeningSession?
    @Query("""UPDATE history SET listenedMs=MAX(listenedMs,:listenedMs),completed=MAX(completed,:completed),
        selectedByUser=MAX(selectedByUser,:selectedByUser),earlySkip=MAX(earlySkip,:earlySkip) WHERE id=:id""")
    suspend fun advanceSession(id:String,listenedMs:Long,completed:Boolean,
        selectedByUser:Boolean=false,earlySkip:Boolean=false)
    @Transaction suspend fun putSession(session:ListeningSession) {
        if(session.id.isBlank() || session.trackId.isBlank() || session.startedAt<0 || session.listenedMs<0)
            throw SourceFailure("Некорректная запись прослушивания")
        val existing=this.session(session.id)
        if(existing!=null && (existing.trackId!=session.trackId || existing.startedAt!=session.startedAt))
            throw SourceFailure("Конфликт идентификатора прослушивания")
        insertSession(session)
        advanceSession(session.id,session.listenedMs,session.completed,session.selectedByUser,session.earlySkip)
    }
    @Query("SELECT COALESCE(SUM(listenedMs),0) FROM history") fun listenedMs(): kotlinx.coroutines.flow.Flow<Long>
    @RawQuery(observedEntities = [ListeningSession::class, Track::class])
    fun observeReportChanges(query: androidx.sqlite.db.SupportSQLiteQuery): kotlinx.coroutines.flow.Flow<Int>
    @Query("""SELECT COALESCE(SUM(listenedMs),0) AS totalMs, COUNT(*) AS sessions,
        COALESCE(SUM(CASE WHEN completed THEN 1 ELSE 0 END),0) AS completedSessions,
        COUNT(DISTINCT trackId) AS uniqueTracks FROM history
        WHERE startedAt >= :start AND startedAt <= :end AND listenedMs > 0""")
    suspend fun reportTotals(start: Long, end: Long): ReportTotals
    @Query("SELECT MIN(startedAt) FROM history WHERE startedAt >= 0 AND startedAt <= :end AND listenedMs > 0")
    suspend fun firstMeasuredListening(end: Long): Long?

    @Transaction suspend fun annualReport(year: Int?, now: Long, zone: java.time.ZoneId): AnnualListeningReport {
        val currentYear = java.time.Instant.ofEpochMilli(now).atZone(zone).year
        val firstYear = firstMeasuredListening(now)?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).year }
        val availableYears = (firstYear ?: currentYear)..currentYear
        val selected = year?.takeIf { it in availableYears } ?: currentYear
        val window = ReportCalendar.yearWindow(selected, now, zone)
        val start = window.startInclusive
        val end = window.endInclusive
        return annualListeningReport(availableYears, window, reportTotals(start, end), reportDays(window.dailyQuery()),
            reportTopTracks(start, end), reportTopArtists(start, end))
    }

    @Transaction suspend fun monthlyReport(
        month: java.time.YearMonth?,
        now: Long,
        zone: java.time.ZoneId,
    ): MonthlyListeningReport {
        val currentMonth = java.time.YearMonth.from(java.time.Instant.ofEpochMilli(now).atZone(zone))
        val firstMonth = firstMeasuredListening(now)?.let {
            java.time.YearMonth.from(java.time.Instant.ofEpochMilli(it).atZone(zone))
        } ?: currentMonth
        val latestComplete = currentMonth.minusMonths(1).coerceAtLeast(firstMonth)
        val selected = month?.coerceIn(firstMonth, currentMonth) ?: latestComplete
        val window = ReportCalendar.monthWindow(selected, now, zone)
        val start = window.startInclusive
        val end = window.endInclusive
        return MonthlyListeningReport(selected, firstMonth, currentMonth, reportTotals(start, end),
            ReportCalendar.dailyListening(window, reportDays(window.dailyQuery())),
            reportTopTracks(start, end).take(5), reportTopArtists(start, end).take(5))
    }

    @RawQuery suspend fun reportDays(query: androidx.sqlite.db.SupportSQLiteQuery): List<ReportDaySum>
    @Query("""SELECT t.*, SUM(h.listenedMs) AS listenedMs, COUNT(*) AS sessions
        FROM history h JOIN tracks t ON t.id=h.trackId
        WHERE h.startedAt >= :start AND h.startedAt <= :end AND h.listenedMs > 0
        GROUP BY h.trackId ORDER BY listenedMs DESC, h.trackId LIMIT 10""")
    suspend fun reportTopTracks(start: Long, end: Long): List<RankedTrack>
    @Query("""SELECT CASE WHEN t.artist IS NULL OR TRIM(t.artist)='' THEN 'Неизвестный исполнитель'
        ELSE TRIM(t.artist) END AS name, SUM(h.listenedMs) AS listenedMs, COUNT(*) AS sessions
        FROM history h LEFT JOIN tracks t ON t.id=h.trackId
        WHERE h.startedAt >= :start AND h.startedAt <= :end AND h.listenedMs > 0
        AND LOWER(TRIM(COALESCE(t.artist,''))) NOT IN ('','unknown artist','unknown','неизвестный исполнитель','<unknown>')
        GROUP BY TRIM(t.artist) ORDER BY listenedMs DESC, name COLLATE NOCASE, name""")
    suspend fun reportArtistRows(start: Long, end: Long): List<RankedArtist>
    @Query("""SELECT DISTINCT TRIM(t.artist) FROM history h JOIN tracks t ON t.id=h.trackId
        WHERE h.startedAt <= :end AND h.listenedMs > 0""")
    suspend fun listeningArtistNames(end: Long): List<String>
    @Transaction
    suspend fun listeningSummary(end: Long): ListeningSummary {
        val totals = reportTotals(Long.MIN_VALUE, end)
        val artists = listeningArtistNames(end).mapNotNull(::reportArtistKey).toSet()
        return ListeningSummary(totals.totalMs, totals.uniqueTracks, artists.size)
    }
    @Transaction suspend fun reportTopArtists(start:Long,end:Long):List<RankedArtist> =
        normalizeReportArtists(reportArtistRows(start,end))
    @Transaction
    @Query("""SELECT * FROM history WHERE startedAt >= :start AND startedAt <= :end AND listenedMs > 0
        ORDER BY startedAt DESC, id DESC LIMIT 100""")
    suspend fun reportHistory(start: Long, end: Long): List<HistoryItem>
    @Transaction suspend fun reportSnapshot(window: ReportWindow): ReportSnapshot {
        val previous = if (window.previousStartInclusive != null && window.previousEndInclusive != null)
            reportTotals(window.previousStartInclusive, window.previousEndInclusive).totalMs else null
        return ReportSnapshot(reportTotals(window.startInclusive, window.endInclusive), previous,
            reportDays(window.dailyQuery()), reportTopTracks(window.startInclusive, window.endInclusive),
            reportTopArtists(window.startInclusive, window.endInclusive), reportHistory(window.startInclusive, window.endInclusive))
    }
    @Query("SELECT t.* FROM tracks t JOIN history h ON h.trackId=t.id GROUP BY t.id ORDER BY MAX(h.startedAt) DESC,t.id LIMIT 20")
    fun recent(): kotlinx.coroutines.flow.Flow<List<Track>>
    @Transaction @Query("SELECT * FROM offline_downloads ORDER BY updatedAt DESC,trackId")
    fun downloads():kotlinx.coroutines.flow.Flow<List<DownloadWithTrack>>
    @Query("SELECT trackId, uri, mimeType, generation FROM offline_downloads WHERE state='complete' AND uri!=''")
    fun observeCompletedOfflineAssets(): kotlinx.coroutines.flow.Flow<List<CompletedOfflineRow>>
    @Query("SELECT * FROM offline_downloads WHERE trackId=:id") suspend fun download(id:String):OfflineDownload?
    @Query("SELECT * FROM offline_downloads WHERE trackId=:id")
    fun observeDownload(id:String): kotlinx.coroutines.flow.Flow<OfflineDownload?>
    @Query("SELECT * FROM offline_downloads WHERE trackId IN (:ids) AND state='complete'")
    suspend fun completedDownloads(ids:List<String>):List<OfflineDownload>
    @Query("SELECT * FROM offline_downloads") suspend fun allDownloads():List<OfflineDownload>
    @Query("SELECT * FROM offline_downloads WHERE state != 'complete'")
    suspend fun incompleteDownloads(): List<OfflineDownload>
    @Query("SELECT * FROM offline_downloads WHERE state='complete'")
    suspend fun allCompleteDownloads(): List<OfflineDownload>
    @Query("""UPDATE offline_downloads SET generation=:replacement, state='failed', error=:error,
        bytes=0, total=-1, percent=-1, uri='', mimeType='', retryNotBefore=0, retryAttempts=0, updatedAt=:time
        WHERE trackId=:id AND generation=:generation AND state='complete'""")
    suspend fun markCompleteMissing(
        id: String,
        generation: String,
        replacement: String,
        error: String,
        time: Long = System.currentTimeMillis(),
    ): Int
    @Query("SELECT * FROM offline_downloads WHERE state='queued' AND retryNotBefore<=:now ORDER BY updatedAt ASC, trackId ASC LIMIT 1")
    suspend fun nextQueuedDownload(now: Long): OfflineDownload?
    @Query("UPDATE offline_downloads SET generation=:workerGen, state='preparing', updatedAt=:time WHERE trackId=:id AND generation=:expectedGen AND state='queued'")
    suspend fun claimQueuedDownload(id: String, expectedGen: String, workerGen: String, time: Long = System.currentTimeMillis()): Int
    @Query("SELECT id FROM tracks WHERE id IN (:ids)")
    suspend fun existingTrackIds(ids: List<String>): List<String>
    @Query("SELECT * FROM offline_downloads WHERE trackId IN (:ids)")
    suspend fun downloadsByTrackIds(ids: List<String>): List<OfflineDownload>
    @Query("SELECT trackId FROM offline_downloads")
    suspend fun allDownloadTrackIds(): List<String>
    @Upsert suspend fun putDownload(download:OfflineDownload)
    @Upsert suspend fun putDownloads(downloads: List<OfflineDownload>)
    @Query("UPDATE offline_downloads SET state=:state,error=:error,updatedAt=:time WHERE trackId=:id AND generation=:generation")
    suspend fun downloadState(id:String,generation:String,state:String,error:String="",time:Long=System.currentTimeMillis()):Int
    @Query("""UPDATE offline_downloads SET generation=:replacement,state='queued',error=:error,updatedAt=:time,
        retryNotBefore=:notBefore,retryAttempts=:attempts WHERE trackId=:id AND generation=:generation
        AND state IN ('queued','preparing','downloading')""")
    suspend fun deferDownload(id: String, generation: String, replacement: String, notBefore: Long, attempts: Int,
        error: String, time: Long = System.currentTimeMillis()): Int
    @Query("""UPDATE offline_downloads SET generation=:replacement,state='queued',error=:error,updatedAt=:time,
        retryNotBefore=:notBefore WHERE trackId=:id AND generation=:generation
        AND state IN ('queued','preparing','downloading')""")
    suspend fun deferTransientRetry(id: String, generation: String, replacement: String, notBefore: Long,
        error: String, time: Long = System.currentTimeMillis()): Int
    @Query("UPDATE offline_downloads SET bytes=:bytes,total=:total,percent=:percent WHERE trackId=:id AND generation=:generation AND state='downloading'")
    suspend fun downloadProgress(id:String,generation:String,bytes:Long,total:Long,percent:Float)
    @Query("UPDATE offline_downloads SET bytes=0,total=-1,percent=-1 WHERE trackId=:id AND generation=:generation")
    suspend fun resetDownloadProgress(id: String, generation: String): Int
    @Query("UPDATE offline_downloads SET state='failed',error=:error,bytes=0,total=-1,percent=-1,updatedAt=:time WHERE trackId=:id AND generation=:generation")
    suspend fun failAndResetDownload(id: String, generation: String, error: String, time: Long = System.currentTimeMillis()): Int
    @Query("""UPDATE offline_downloads SET state='complete',retryNotBefore=0,retryAttempts=0,bytes=:bytes,total=:total,percent=100,error='',updatedAt=:time
        WHERE trackId=:id AND generation=:generation AND state='downloading'""")
    suspend fun completeDownload(id:String,generation:String,bytes:Long,total:Long,time:Long=System.currentTimeMillis()):Int
    @Query("""UPDATE offline_downloads SET generation=:replacement,state='paused',retryNotBefore=0,retryAttempts=0,error='',updatedAt=:time
        WHERE trackId=:id AND generation=:generation AND state IN ('queued','preparing','downloading')""")
    suspend fun pauseDownload(id:String,generation:String,replacement:String,time:Long=System.currentTimeMillis()):Int
    @Query("UPDATE offline_downloads SET uri=:uri,mimeType=:mime WHERE trackId=:id AND generation=:generation AND state='preparing'")
    suspend fun downloadSource(id:String,generation:String,uri:String,mime:String):Int
    @Query("UPDATE offline_downloads SET state='queued' WHERE trackId=:id AND generation=:generation AND state IN ('preparing','downloading')")
    suspend fun downloadInterrupted(id:String,generation:String)
    @Query("DELETE FROM offline_downloads WHERE trackId=:id AND generation=:generation")
    suspend fun deleteDownload(id:String,generation:String)
    @Query("DELETE FROM tracks WHERE id=:id AND favorite=0 AND localUri='' AND importedPlayCount=0 AND NOT EXISTS(SELECT 1 FROM playlist_tracks WHERE trackId=:id) AND NOT EXISTS(SELECT 1 FROM history WHERE trackId=:id) AND NOT EXISTS(SELECT 1 FROM offline_downloads WHERE trackId=:id)")
    suspend fun deleteTransientTrackIfUnused(id: String): Int
}

/**
 * The track row of a write that is not a checkpoint.
 *
 * The row the user deleted is not written again: the delete took its history, its playlist
 * entries, its offline row and its identity rows away, and a write that put the row back would
 * leave a track with none of them.
 */
internal suspend fun LibraryDao.putTrack(track:Track) {
    if(DeletedTracks.isDeleted(track.id))return
    val existing = this.track(track.id)
    val merged = track.preservingLibraryState(existing)
    if (merged == existing) return
    put(merged)
}

data class CompletedOfflineRow(
    val trackId: String,
    val uri: String,
    val mimeType: String,
    val generation: String,
)

/** Queue/search snapshots are not authority to replace a separately attached local grant. */
internal fun Track.preservingLibraryState(old:Track?,refreshLocalMetadata:Boolean=false):Track {
    if(old==null)return this
    if(old.source!=source || old.sourceId!=sourceId)throw SourceFailure("Конфликт источника трека в библиотеке")
    // A queued/local playlist snapshot can predate a tag scan or explicit file
    // attachment. Only refresh() is authoritative for existing local metadata.
    if(source=="local" && !refreshLocalMetadata)return old
    val keepAttachment=source=="local" && old.localUri.isNotBlank()
    return copy(favorite=old.favorite,addedAt=old.addedAt,
        importedPlayCount=maxOf(old.importedPlayCount,importedPlayCount),
        importedLastPlayed=maxOf(old.importedLastPlayed,importedLastPlayed),
        importedDownloaded=old.importedDownloaded || importedDownloaded,
        localUri=if(keepAttachment)old.localUri else localUri,
        mimeType=if(keepAttachment && old.mimeType.isNotBlank())old.mimeType else mimeType)
}

@Database(
    entities = [Track::class, Playlist::class, PlaylistTrack::class, ListeningSession::class, OfflineDownload::class,
        SmartPlaylist::class, ProviderMapping::class, LocalTrackAlias::class, WaveRecording::class,
        WaveRecordingLink::class, WaveEvent::class, TrackAvailabilityEntry::class],
    version = 11,
    exportSchema = true,
)
abstract class LibraryDatabase: RoomDatabase() {
    abstract fun library():LibraryDao
    companion object {
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlist_tracks ADD COLUMN availability TEXT")
                db.execSQL("""CREATE TABLE IF NOT EXISTS track_availability (
                    trackId TEXT NOT NULL PRIMARY KEY, status TEXT NOT NULL,
                    reason TEXT NOT NULL, checkedAt INTEGER NOT NULL)""")
            }
        }
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playlist_tracks_playlistId_position_trackId ON playlist_tracks (playlistId, position, trackId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_addedAt_id ON tracks (addedAt DESC, id ASC)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_history_trackId_startedAt ON history (trackId ASC, startedAt DESC)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_downloads_state_updatedAt_trackId_retryNotBefore ON offline_downloads (state, updatedAt, trackId, retryNotBefore)")
            }
        }
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playlist_tracks_playlistId_position_trackId ON playlist_tracks (playlistId, position, trackId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_addedAt_id ON tracks (addedAt DESC, id ASC)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_history_trackId_startedAt ON history (trackId ASC, startedAt DESC)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_downloads_state_updatedAt_trackId_retryNotBefore ON offline_downloads (state, updatedAt, trackId, retryNotBefore)")
            }
        }
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS wave_recordings (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL,
                    artistKey TEXT NOT NULL, titleKey TEXT NOT NULL, durationMs INTEGER NOT NULL,
                    mbid TEXT, isrc TEXT, reliableCredit INTEGER NOT NULL, blockedAt INTEGER)""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS wave_recording_links (
                    trackId TEXT NOT NULL PRIMARY KEY, recordingId INTEGER NOT NULL, source TEXT NOT NULL,
                    sourceId TEXT NOT NULL, reason TEXT NOT NULL, linkedAt INTEGER NOT NULL,
                    FOREIGN KEY(recordingId) REFERENCES wave_recordings(id))""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS wave_events (
                    id TEXT NOT NULL PRIMARY KEY, recordingId INTEGER NOT NULL, trackId TEXT,
                    sessionId TEXT, kind TEXT NOT NULL, occurredAt INTEGER NOT NULL,
                    FOREIGN KEY(recordingId) REFERENCES wave_recordings(id))""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_wave_recordings_artistKey_titleKey ON wave_recordings (artistKey, titleKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_wave_recording_links_recordingId ON wave_recording_links (recordingId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_wave_recording_links_source_sourceId ON wave_recording_links (source, sourceId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_wave_events_recordingId ON wave_events (recordingId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_wave_events_occurredAt ON wave_events (occurredAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_wave_events_trackId ON wave_events (trackId)")
            }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlist_tracks ADD COLUMN savedByUser INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE history ADD COLUMN selectedByUser INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE history ADD COLUMN earlySkip INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_source_localUri ON tracks (source, localUri)")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE offline_downloads ADD COLUMN retryNotBefore INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE offline_downloads ADD COLUMN retryAttempts INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_3_4=object:Migration(3,4) {
            override fun migrate(db:SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN importedPlayCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN importedLastPlayed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN importedDownloaded INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_addedAt ON tracks(addedAt)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS provider_mappings (
                    trackId TEXT NOT NULL, source TEXT NOT NULL,sourceId TEXT NOT NULL,
                    title TEXT NOT NULL,artist TEXT NOT NULL,album TEXT NOT NULL,durationMs INTEGER NOT NULL,
                    PRIMARY KEY(trackId,source), FOREIGN KEY(trackId) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS local_track_aliases (
                    portableId TEXT NOT NULL PRIMARY KEY,trackId TEXT NOT NULL,
                    FOREIGN KEY(trackId) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_track_aliases_trackId ON local_track_aliases(trackId)")
            }
        }
        val MIGRATION_2_3=object:Migration(2,3) {
            override fun migrate(db:SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS smart_playlists (
                    id TEXT NOT NULL PRIMARY KEY,name TEXT NOT NULL,rulesJson TEXT NOT NULL,createdAt INTEGER NOT NULL)""")
            }
        }
        val MIGRATION_1_2=object:Migration(1,2) {
            override fun migrate(db:SupportSQLiteDatabase) {db.execSQL("""CREATE TABLE IF NOT EXISTS offline_downloads (
                trackId TEXT NOT NULL PRIMARY KEY,generation TEXT NOT NULL,state TEXT NOT NULL,
                bytes INTEGER NOT NULL,total INTEGER NOT NULL,percent REAL NOT NULL,error TEXT NOT NULL,
                uri TEXT NOT NULL,mimeType TEXT NOT NULL,updatedAt INTEGER NOT NULL,
                FOREIGN KEY(trackId) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")}
        }
    }
}

