package ru.nedotify.app.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import org.json.JSONTokener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class DesktopLibraryImport(private val context: Context) {
    suspend fun inspectDocuments(uris:List<Uri>,origin:String):DesktopImportPreview=withContext(Dispatchers.IO) {
        val database = uris.distinct().singleOrNull()
            ?: throw SourceFailure("Выберите один файл .db, скопированный после закрытия настольного плеера")
        inspect(database, origin)
    }

    private suspend fun inspect(uri: Uri, origin: String): DesktopImportPreview = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") throw SourceFailure("Выберите копию БД через системное окно")
        val name = "desktop-import-${UUID.randomUUID()}"
        val temp = File(context.cacheDir, "$name.db")
        try {
            copyDocument(uri, temp)
            ensureActive()
            if (!headerOk(temp)) throw SourceFailure("Выберите файл .db SQLite, скопированный после закрытия плеера")
            val wasWal=isWal(temp)
            // Only the selected database is staged. A separate WAL has no verifiable link
            // to that database, even when its internal checksums are valid.
            val coroutine=currentCoroutineContext()
            readSnapshot(temp, origin, wasWal) {coroutine.ensureActive()}
        } catch (error: java.util.concurrent.CancellationException) { throw error }
        catch (error: SourceFailure) { throw error }
        catch (_: OutOfMemoryError) {
            // An allocation failure is an `Error`, not an `Exception`: it used to escape every
            // `catch (Exception)` and killed the process. A copy that does not fit is a failed
            // import, not a crash.
            throw SourceFailure("Не удалось прочитать БД. Копия слишком велика для памяти устройства")
        }
        catch (_: Exception) {
            throw SourceFailure("Не удалось прочитать БД. Закройте настольный плеер и выберите полную копию NeDotify .db")
        }
        finally {
            temp.delete()
            File(context.cacheDir, "$name.db-wal").delete()
            File(context.cacheDir, "$name.db-shm").delete()
        }
    }

    /** Only fixed, allowlisted columns are queried; source DB is never modified. */
    internal fun readSnapshot(file: File, origin: String, walMode: Boolean = false,checkActive:()->Unit={}): DesktopImportPreview =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
            val check = db.rawQuery("PRAGMA quick_check(1)", null).use { it.moveToFirst() && it.getString(0) == "ok" }
            if (!check) throw SourceFailure("Копия БД повреждена")
            val journal = db.rawQuery("PRAGMA journal_mode", null).use { if (it.moveToFirst()) it.getString(0).orEmpty() else "" }
            fun rows(table: String, columns: List<String>, maximum: Int, required: Boolean = true): List<Map<String, Any?>> {
                val exists = db.rawQuery("SELECT type FROM sqlite_master WHERE name=?", arrayOf(table)).use { it.moveToFirst() && it.getString(0) == "table" }
                if (!exists) { if (required) throw SourceFailure("В копии нет таблицы $table") else return emptyList() }
                val available = db.rawQuery("PRAGMA table_info(\"$table\")", null).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name"))) } }
                val identityColumns=if(table=="playlist_tracks")setOf("playlist_id","track_id") else setOf("id")
                if(!available.containsAll(identityColumns))throw SourceFailure("Неподдерживаемая схема БД ПК: нет идентификаторов в $table")
                val selected = columns.filter { it in available }
                if (selected.isEmpty()) throw SourceFailure("Неподдерживаемая схема БД ПК")
                // The identifiers come from the untrusted copy: they are checked against a strict
                // allow-list and quoted before they reach the SQL text.
                selected.forEach { if (!identifier.matches(it)) throw SourceFailure("Неподдерживаемая схема БД ПК") }
                val projection = selected.joinToString(",") { "\"$it\"" }
                val table0=DesktopRows.of(selected)
                return db.rawQuery("SELECT $projection FROM \"$table\" LIMIT ${maximum + 1}", null).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            checkActive()
                            if (size >= maximum) throw SourceFailure("В таблице $table слишком много записей")
                            val cells=arrayOfNulls<Any?>(selected.size)
                            selected.indices.forEach { index -> cells[index] = when (cursor.getType(index)) {
                                Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                                Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                                Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
                                else -> null
                            } }
                            add(table0.row(cells))
                        }
                    }
                }
            }
            val trackColumns = DesktopColumns.FULL.tracks.toList()
            val playlistColumns = listOf("id", "name", "created_at", "is_smart", "smart_rules_json")
            val linkColumns = listOf("playlist_id", "track_id", "position", "availability")
            val historyColumns = listOf("id", "track_id", "played_at", "duration_listened", "listening_measured", "completed")
            val smartColumns = listOf("id", "name", "rule_json", "created_at")
            val columns = DesktopColumns(
                tracks = availableColumns(db, "tracks", trackColumns),
                playlists = availableColumns(db, "playlists", playlistColumns),
                playlistTracks = availableColumns(db, "playlist_tracks", linkColumns),
                history = availableColumns(db, "history", historyColumns),
                smartPlaylists = availableColumns(db, "smart_playlists", smartColumns),
            )
            val preview = DesktopLibraryConverter.convert(origin,
                rows("tracks", trackColumns, 20_000),
                rows("playlists", playlistColumns, 2_000),
                rows("playlist_tracks", linkColumns, 100_000),
                rows("history", historyColumns, 100_000, required = false),
                System.currentTimeMillis(),
                rows("smart_playlists", smartColumns, 100, required = false),
                columns,readSourceIdentity(db))
            val notice = buildList {
                add(preview.notice)
                if (walMode || journal.equals("wal", true)) {
                    add("База использует режим WAL. Если файл скопирован при работающем плеере, в нём может не быть последних изменений. " +
                        "Для полной копии закройте настольный плеер и скопируйте файл .db заново.")
                }
            }.joinToString("\n\n")
            return DesktopImportPreview(preview.backup, notice)
        }

    /** The columns a table really has; a table that is not there at all has none. */
    private fun availableColumns(db: SQLiteDatabase, table: String, columns: List<String>): Set<String> {
        val exists = db.rawQuery("SELECT type FROM sqlite_master WHERE name=?", arrayOf(table)).use { it.moveToFirst() && it.getString(0) == "table" }
        if (!exists) return emptySet()
        val available = db.rawQuery("PRAGMA table_info(\"$table\")", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name"))) }
        }
        return columns.filter { it in available }.toSet()
    }

    private suspend fun copyDocument(uri: Uri, target: File) {
        context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { output ->
            val buffer = ByteArray(32 * 1024); var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive(); val count = input.read(buffer); if (count < 0) break
                total += count; if (total > 128L * 1024 * 1024) throw SourceFailure("Копия БД больше 128 МБ")
                output.write(buffer, 0, count)
            }
        } } ?: throw SourceFailure("Не удалось прочитать копию ПК")
    }

    private fun readSourceIdentity(db:SQLiteDatabase):String? {
        val columns=availableColumns(db,"settings",listOf("key","value"))
        if(!columns.containsAll(listOf("key","value")))return null
        return db.rawQuery("SELECT \"value\" FROM \"settings\" WHERE \"key\"=? LIMIT 1",arrayOf("portable_library_id")).use {
            if(!it.moveToFirst())null else runCatching {JSONTokener(it.getString(0)).nextValue() as? String}.getOrNull()
        }
    }

    private fun headerOk(file: File): Boolean {
        val header = file.inputStream().use { input -> ByteArray(16).also { buffer ->
            var offset = 0
            while (offset < buffer.size) { val count = input.read(buffer, offset, buffer.size - offset); if (count < 0) break; offset += count }
        } }
        return header.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))
    }

    /**
     * Whether the copy of the database is in the write-ahead log mode.
     *
     * The read must be complete: a single `read()` may return fewer bytes than asked for, and
     * a header that was read half way would look like a database without the log.
     */
    private fun isWal(file: File): Boolean {
        val header = file.inputStream().use { input -> ByteArray(20).also { buffer ->
            var offset = 0
            while (offset < buffer.size) { val count = input.read(buffer, offset, buffer.size - offset); if (count < 0) break; offset += count }
        } }
        if (header.size < 20) return false
        return header[18].toInt() == 2 || header[19].toInt() == 2
    }

    companion object {
        /** The identifiers that may reach the SQL text of the copy. */
        private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]*")
    }
}
