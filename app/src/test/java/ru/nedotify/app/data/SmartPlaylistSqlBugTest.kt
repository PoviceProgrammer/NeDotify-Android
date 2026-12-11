package ru.nedotify.app.data

import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Test

class SmartPlaylistSqlBugTest {
    @Test
    fun zeroListenedHistorySessionDoesNotMarkTrackAsPlayedOrSetLastPlayed() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.createStatement().use { st ->
                st.execute(
                    """CREATE TABLE tracks (
                        id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL,
                        album TEXT NOT NULL, durationMs INTEGER NOT NULL, source TEXT NOT NULL,
                        sourceId TEXT NOT NULL, sourceUrl TEXT NOT NULL, localUri TEXT NOT NULL,
                        coverUrl TEXT NOT NULL, favorite INTEGER NOT NULL, addedAt INTEGER NOT NULL,
                        mimeType TEXT NOT NULL, importedPlayCount INTEGER NOT NULL DEFAULT 0,
                        importedLastPlayed INTEGER NOT NULL DEFAULT 0,
                        importedDownloaded INTEGER NOT NULL DEFAULT 0)"""
                )
                st.execute(
                    """CREATE TABLE history (
                        id TEXT NOT NULL PRIMARY KEY, trackId TEXT NOT NULL,
                        startedAt INTEGER NOT NULL, listenedMs INTEGER NOT NULL, completed INTEGER NOT NULL,
                        selectedByUser INTEGER NOT NULL DEFAULT 0, earlySkip INTEGER NOT NULL DEFAULT 0)"""
                )
                st.execute("CREATE TABLE playlist_tracks (trackId TEXT NOT NULL, savedByUser INTEGER NOT NULL DEFAULT 0)")
                st.execute(
                    """CREATE TABLE offline_downloads (
                        trackId TEXT NOT NULL PRIMARY KEY, generation TEXT NOT NULL, state TEXT NOT NULL,
                        bytes INTEGER NOT NULL, total INTEGER NOT NULL, percent REAL NOT NULL,
                        error TEXT NOT NULL, uri TEXT NOT NULL, mimeType TEXT NOT NULL, updatedAt INTEGER NOT NULL)"""
                )
                st.execute(
                    """INSERT INTO tracks VALUES (
                        'soundcloud:1','New Track','Artist','',180000,'soundcloud','1','','','',0,100,'',0,0,0)"""
                )
                st.execute("INSERT INTO history (id,trackId,startedAt,listenedMs,completed) VALUES ('s1','soundcloud:1',500,0,0)")
            }
            val sql = DISCOVERY_CANDIDATES_SQL.replace(":now", "1000")
            db.createStatement().use { st ->
                st.executeQuery(sql).use { rs ->
                    assertEquals(true, rs.next())
                    assertEquals(0L, rs.getLong("listenedMs"))
                    assertEquals(0, rs.getInt("playCount"))
                    assertEquals(0L, rs.getLong("lastPlayed"))
                }
            }
        }
    }
}
