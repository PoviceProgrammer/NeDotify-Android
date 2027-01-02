package ru.nedotify.app.data

import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Execute the production migration SQL against real SQLite, then compare with Room's schema. */
class LibraryMigrationJvmTest {
    @Test fun performanceQueriesPreserveFullRowsAndStableOrder() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            createSchema(db, 9)
            populatePerformanceFixture(db)
            val playlistId = "'p'"
            val oldPlaylist = "SELECT t.* FROM tracks t JOIN playlist_tracks pt ON t.id=pt.trackId " +
                "WHERE pt.playlistId=$playlistId ORDER BY pt.position,t.id"
            val expectedPlaylist = query(db, oldPlaylist)
            assertEquals(600, expectedPlaylist.size)
            for (method in listOf("playlistTracks", "observePlaylist")) {
                assertEquals(expectedPlaylist, query(db, daoQuery(method).replace(":id", playlistId)))
            }
            assertEquals(listOf(listOf("150")), query(db, daoQuery("nextPosition").replace(":id", playlistId)))

            val covers = daoQuery("playlistCovers")
            assertEquals(
                listOf(listOf("empty", ""), listOf("no-cover", ""), listOf("p", "cover-t001")),
                query(db, covers).sortedBy { it.first() }
            )
            val oldRecent = "SELECT t.* FROM tracks t JOIN history h ON h.trackId=t.id GROUP BY t.id " +
                "ORDER BY MAX(h.startedAt) DESC,t.id LIMIT 20"
            assertEquals(20, query(db, oldRecent).size)
            assertEquals(query(db, oldRecent), query(db, daoQuery("recent")))
            assertEquals(
                query(db, "SELECT * FROM tracks ORDER BY addedAt DESC,id"),
                query(db, daoQuery("observeTracks"))
            )

            val nextDownload = daoQuery("nextQueuedDownload")
            val expected = "SELECT * FROM offline_downloads WHERE state='queued' AND retryNotBefore<=100 " +
                "ORDER BY updatedAt ASC, trackId ASC LIMIT 1"
            assertEquals(query(db, expected), query(db, nextDownload.replace(":now", "100")))
            assertEquals("t002", query(db, expected).single().first())

            for ((method, sql) in listOf(
                "playlistCovers" to covers,
                "playlistTracks" to daoQuery("playlistTracks").replace(":id", playlistId),
                "observeTracks" to daoQuery("observeTracks"),
                "recent" to daoQuery("recent"),
                "nextQueuedDownload" to nextDownload.replace(":now", "100")
            )) {
                val plan = query(db, "EXPLAIN QUERY PLAN $sql").map { it.last().orEmpty() }
                println("$method plan: $plan")
                if (method != "recent") {
                    assertFalse("$method uses a temporary sort: $plan", plan.any { "TEMP B-TREE" in it })
                }
                val requiredIndex = when (method) {
                    "playlistCovers", "playlistTracks" -> "index_playlist_tracks_playlistId_position_trackId"
                    "observeTracks" -> "index_tracks_addedAt_id"
                    "nextQueuedDownload" -> "index_offline_downloads_state_updatedAt_trackId_retryNotBefore"
                    else -> null
                }
                if (requiredIndex != null) {
                    assertTrue("$method does not use $requiredIndex: $plan", plan.any { requiredIndex in it })
                }
            }
        }
    }

    private fun populatePerformanceFixture(db: Connection) {
        execute(db, """WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<600)
            INSERT INTO tracks(id,title,artist,album,durationMs,source,sourceId,sourceUrl,localUri,
                coverUrl,favorite,addedAt,mimeType)
            SELECT printf('t%03d',i), 'Title '||i, 'Artist', 'Album',180000,'local','','',
                'content://fixture/'||i, CASE WHEN i=1 THEN 'cover-t001' WHEN i%4=0 THEN ' ' ELSE '' END,
                i%2,i/30,'audio/mpeg' FROM n""")
        execute(db, "INSERT INTO playlists VALUES ('p','Playlist',1),('empty','Empty',2),('no-cover','Blank',3)")
        execute(db, """INSERT INTO playlist_tracks(playlistId,trackId,position,savedByUser)
            SELECT 'p',id,(CAST(substr(id,2) AS INTEGER)-1)/4,1 FROM tracks""")
        execute(db, """INSERT INTO playlist_tracks(playlistId,trackId,position,savedByUser)
            SELECT 'no-cover',id,0,1 FROM tracks WHERE id IN ('t003','t004')""")
        execute(db, """WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<1200)
            INSERT INTO history(id,trackId,startedAt,listenedMs,completed,selectedByUser,earlySkip)
            SELECT 'h'||i,printf('t%03d',(i*17)%600+1),i/20,60000,1,0,0 FROM n""")
        execute(db, "INSERT INTO history VALUES ('orphan','deleted',999999,60000,1,0,0)")
        execute(db, """INSERT INTO offline_downloads(trackId,generation,state,bytes,total,percent,error,uri,mimeType,
            updatedAt,retryNotBefore,retryAttempts)
            SELECT id,'gen',CASE WHEN CAST(substr(id,2) AS INTEGER)<30 THEN 'queued' ELSE 'complete' END,
                999,999,100,'','uri','audio/mpeg',CAST(substr(id,2) AS INTEGER)/10,
                CASE WHEN id='t001' THEN 101 ELSE 0 END,0 FROM tracks""")
        execute(db, "ANALYZE")
    }

    private fun daoQuery(method: String): String {
        val dao = source("ru/nedotify/app/data/Models.kt")
        return requireNotNull(Regex("""@Query\("([^"]+)"\)\s+(?:suspend\s+)?fun\s+$method\(""").find(dao)) {
            "Cannot locate DAO query $method"
        }.groupValues[1]
    }

    @Test fun flowDiscoverySamplesBeyondTheFirstFiveThousandRows() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            createSchema(db, 7)
            execute(db,"""WITH RECURSIVE rows(n) AS (
                SELECT 1 UNION ALL SELECT n+1 FROM rows WHERE n<10000
            )
            INSERT INTO tracks(id,title,artist,album,durationMs,source,sourceId,sourceUrl,localUri,coverUrl,favorite,addedAt,mimeType)
            SELECT printf('%05d',n),'Track','Artist','Album',180000,'local','','','content://sample/'||n,'',0,n,'audio/mpeg'
            FROM rows""")
            val sql = FLOW_DISCOVERY_CANDIDATES_SQL.replace(":now", "10000")
                .replace("ORDER BY RANDOM()", "ORDER BY id")
            val ids = query(db, "SELECT id FROM ($sql)").map {requireNotNull(it.single()).toInt()}
            assertEquals(5000, ids.size)
            assertEquals(5000, ids.distinct().size)
            assertTrue(ids.contains(1))
            assertTrue(ids.contains(10000))
        }
    }

    @Test fun discoveryAggregatesMeasuredDaysReplaysAndRecentEarlySkips() {
        val day = 86_400_000L
        val now = 50 * day
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            createSchema(db, 7)
            execute(db, """INSERT INTO tracks(id,title,artist,album,durationMs,source,sourceId,sourceUrl,localUri,coverUrl,favorite,addedAt,mimeType)
                VALUES('track','Title','Artist','Album',180000,'local','','','','',0,0,'audio/mpeg')""")
            execute(db, """INSERT INTO history VALUES
                ('first','track',${11 * day},30000,0,1,0),
                ('auto','track',${11 * day + 100000},40000,1,0,0),
                ('replay','track',${49 * day},35000,0,1,0),
                ('early','track',${now - 10000},5000,0,0,1),
                ('brief','track',${now - 20000},8000,0,0,0),
                ('expired','track',${19 * day},5000,0,0,1),
                ('future','track',${now + 1},80000,0,1,0)""")
            execute(db, "INSERT INTO playlists VALUES('playlist','Title',123)")
            execute(db, "INSERT INTO playlist_tracks(playlistId,trackId,position) VALUES('playlist','track',0)")
            val candidates = DISCOVERY_CANDIDATES_SQL.replace(":now", now.toString())
            assertEquals(listOf("3", "2", "1", (49 * day).toString(), "1", "1", "0", "1"),
                query(db, """SELECT meaningfulPlays,listeningDays,recentMeaningfulPlays,lastMeaningfulPlay,
                    manualReplays,recentEarlySkips,playlistSaved,playlistLinked FROM ($candidates)""").single())
            execute(db, "UPDATE playlist_tracks SET savedByUser=1")
            assertEquals("1", query(db, "SELECT playlistSaved FROM ($candidates)").single().single())
        }
    }

    @Test fun everyReleasedSchemaMigratesWithoutLosingLibraryData() {
        for(version in 1..10) {
            DriverManager.getConnection("jdbc:sqlite::memory:").use {db->
                execute(db,"PRAGMA foreign_keys=ON")
                createSchema(db,version)
                execute(db,"""INSERT INTO tracks(id,title,artist,album,durationMs,source,sourceId,sourceUrl,localUri,coverUrl,favorite,addedAt,mimeType)
                    VALUES('track','Title','Artist','Album',180000,'local','','','content://retained','',1,123,'audio/mpeg')""")
                execute(db,"INSERT INTO playlists VALUES('playlist','Retained',123)")
                execute(db,"INSERT INTO playlist_tracks(playlistId,trackId,position) VALUES('playlist','track',0)")
                execute(db,"INSERT INTO history(id,trackId,startedAt,listenedMs,completed) VALUES('session','track',123,456,1)")
                if(version>=2)execute(db,"INSERT INTO offline_downloads(trackId,generation,state,bytes,total,percent,error,uri,mimeType,updatedAt) VALUES('track','generation','complete',10,20,50.0,'','uri','audio/mpeg',123)")
                if(version>=3)execute(db,"INSERT INTO smart_playlists VALUES('smart','Мой выбор','{}',123)")
                val adapter=Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader,arrayOf(SupportSQLiteDatabase::class.java)) {_,method,args->
                    if(method.name!="execSQL" || args?.size!=1)throw AssertionError("Unsupported migration method ${method.name}")
                    execute(db,args[0] as String);null
                } as SupportSQLiteDatabase
                if(version==1)LibraryDatabase.MIGRATION_1_2.migrate(adapter)
                if(version<=2)LibraryDatabase.MIGRATION_2_3.migrate(adapter)
                if(version<=3)LibraryDatabase.MIGRATION_3_4.migrate(adapter)
                if(version<=4)LibraryDatabase.MIGRATION_4_5.migrate(adapter)
                if(version<=5)LibraryDatabase.MIGRATION_5_6.migrate(adapter)
                if(version<=6)LibraryDatabase.MIGRATION_6_7.migrate(adapter)
                if(version<=7)LibraryDatabase.MIGRATION_7_8.migrate(adapter)
                if(version<=8)LibraryDatabase.MIGRATION_8_9.migrate(adapter)
                if(version<=9)LibraryDatabase.MIGRATION_9_10.migrate(adapter)
                LibraryDatabase.MIGRATION_10_11.migrate(adapter)
                DriverManager.getConnection("jdbc:sqlite::memory:").use {fresh->
                    createSchema(fresh,11)
                    assertEquals("schema v$version → v11",signature(fresh),signature(db))
                }
                assertEquals(listOf(listOf("content://retained","1","0","0","0")),
                    query(db,"SELECT localUri,favorite,importedPlayCount,importedLastPlayed,importedDownloaded FROM tracks"))
                assertEquals("456",query(db,"SELECT listenedMs FROM history").single().single())
                assertEquals(listOf("0","0"),query(db,"SELECT selectedByUser,earlySkip FROM history").single())
                assertEquals("the playlist entry of the track survives","playlist",
                    query(db,"SELECT playlistId FROM playlist_tracks").single().single())
                assertEquals("0",query(db,"SELECT savedByUser FROM playlist_tracks").single().single())
                assertNull(query(db,"SELECT availability FROM playlist_tracks").single().single())
                execute(db,"INSERT INTO track_availability VALUES('track','available','',123)")
                assertEquals("available",query(db,"SELECT status FROM track_availability WHERE trackId='track'").single().single())
                if(version>=2)assertEquals("the offline download of the track survives","complete",
                    query(db,"SELECT state FROM offline_downloads").single().single())
                if(version>=3)assertEquals("the smart playlist survives","Мой выбор",
                    query(db,"SELECT name FROM smart_playlists").single().single())
                execute(db,"INSERT INTO provider_mappings VALUES('track','youtube','abcdefghijk','Title','Artist','Album',180000)")
                execute(db,"INSERT INTO local_track_aliases VALUES('portable-local:alias','track')")
                execute(db,"DELETE FROM tracks WHERE id='track'")
                assertTrue(query(db,"SELECT * FROM playlist_tracks").isEmpty())
                assertTrue(query(db,"SELECT * FROM provider_mappings").isEmpty())
                assertTrue(query(db,"SELECT * FROM local_track_aliases").isEmpty())
                assertTrue(query(db,"SELECT * FROM offline_downloads").isEmpty())
                assertTrue("the history has no foreign key: the delete path removes it itself",
                    query(db,"SELECT * FROM history").isNotEmpty())
                assertTrue(query(db,"PRAGMA foreign_key_check").isEmpty())
            }
        }
    }

    /**
     * The exported schema must describe the entities of the module.
     *
     * Room writes the schema file from the entity declarations, so a schema that was edited by
     * hand - or an entity that was changed without a new export - is a drift between the two.
     * The migration guard above compares the *migration* with the exported schema; this check
     * compares the exported schema with the *entities*.
     */
    @Test fun theExportedSchemaDescribesTheEntitiesOfTheModule() {
        val entities=entityColumns(source("ru/nedotify/app/data/Models.kt"))
        val exported=schema(11).getJSONArray("entities")
        val tables=mutableSetOf<String>()
        for(index in 0 until exported.length()) {
            val entity=exported.getJSONObject(index)
            val table=entity.getString("tableName")
            tables+=table
            val fields=entity.getJSONArray("fields")
            val columns=mutableSetOf<String>()
            for(field in 0 until fields.length())columns+=fields.getJSONObject(field).getString("columnName")
            assertEquals("the columns of $table",entities[table],columns)
        }
        assertEquals("the tables of the database",entities.keys,tables)
    }

    /** The column names of every entity of the module source, by table name. */
    private fun entityColumns(source:String):Map<String,Set<String>> {
        val result=mutableMapOf<String,Set<String>>()
        var index=0
        while(true) {
            val at=source.indexOf("@Entity(",index)
            if(at<0)break
            val table=Regex("tableName\\s*=\\s*\"([^\"]+)\"").find(source,at)?.groupValues?.get(1)
            val open=source.indexOf("(",source.indexOf("data class ",at))
            val close=matching(source,open)
            if(table!=null)result[table]=parameters(source.substring(open+1,close)).toSet()
            index=close
        }
        return result
    }

    /** The index of the parenthesis that closes the one at [open]. */
    private fun matching(source:String,open:Int):Int {
        var depth=0
        for(index in open until source.length) {
            when(source[index]) {
                '('->depth++
                ')'->{depth--;if(depth==0)return index}
            }
        }
        throw AssertionError("the parentheses of the entity constructor do not close")
    }

    /** The names of the constructor parameters, without their annotations. */
    private fun parameters(body:String):List<String> {
        val parts=mutableListOf<String>();var depth=0;var start=0
        body.forEachIndexed {index,char->
            when(char) {
                '(','[','{'->depth++
                ')',']','}'->depth--
                ','->if(depth==0){parts+=body.substring(start,index);start=index+1}
            }
        }
        parts+=body.substring(start)
        return parts.map {part->
            val plain=Regex("@[A-Za-z_][A-Za-z0-9_]*(\\s*\\([^)]*\\))?").replace(part,"")
            plain.substringBefore(':').trim().removePrefix("val ").removePrefix("var ").trim()
        }.filter {it.isNotEmpty()}
    }

    /** The source of a file of the module, found from the working directory. */
    private fun source(path:String):String {
        var root=File("").absoluteFile
        while(root.parentFile!=null) {
            val file=File(root,"src/main/java/$path")
            if(file.isFile)return file.readText()
            root=root.parentFile
        }
        throw AssertionError("the source file $path was not found")
    }

    private fun createSchema(db:Connection,version:Int) {
        val entities=schema(version).getJSONArray("entities")
        for(index in 0 until entities.length()) {
            val entity=entities.getJSONObject(index);val name=entity.getString("tableName")
            execute(db,entity.getString("createSql").replace("\${TABLE_NAME}",name))
            val indices=entity.optJSONArray("indices") ?: continue
            for(item in 0 until indices.length())execute(db,indices.getJSONObject(item).getString("createSql").replace("\${TABLE_NAME}",name))
        }
    }

    private fun signature(db:Connection):Map<String,List<List<String?>>> = buildMap {
        for(row in query(db,"SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
            val name=row.single()!!
            put("$name columns",query(db,"PRAGMA table_info('$name')").map {it.drop(1)}.sortedBy {it.first()})
            put("$name foreign keys",query(db,"PRAGMA foreign_key_list('$name')").map {it.drop(2)}.sortedBy {it.joinToString()})
            val indices=query(db,"PRAGMA index_list('$name')").filter {it[3]!="pk"}
            for(index in indices) {
                val columns = query(db, "PRAGMA index_xinfo('${index[1]}')")
                    .filter { it[5] == "1" }
                    .map { listOf(it[0], it[2], it[3]) }
                put("$name index ${index[1]} ${index[2]}", columns)
            }
        }
    }

    private fun schema(version:Int):JSONObject {
        var directory=File("").absoluteFile
        while(true) {
            val file=File(directory,"schemas/ru.nedotify.app.data.LibraryDatabase/$version.json")
            if(file.isFile)return JSONObject(file.readText()).getJSONObject("database")
            directory=directory.parentFile ?: throw AssertionError("Room schema $version not found")
        }
    }
    private fun execute(db:Connection,sql:String)=db.createStatement().use {it.execute(sql);Unit}
    private fun query(db:Connection,sql:String):List<List<String?>> = db.createStatement().use {statement->
        statement.executeQuery(sql).use {cursor->buildList {while(cursor.next())add((1..cursor.metaData.columnCount).map {cursor.getString(it)})}}
    }
}
